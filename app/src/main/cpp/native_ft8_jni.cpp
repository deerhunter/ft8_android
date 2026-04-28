#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

extern "C" {
#include <common/monitor.h>
#include <ft8/constants.h>
#include <ft8/decode.h>
#include <ft8/message.h>
}

namespace {

constexpr char kLogTag[] = "GridFoxFt8";

constexpr int kMinScore = 10;
constexpr int kMaxCandidates = 140;
constexpr int kMaxDecodedMessages = 50;
constexpr int kCallsignHashtableSize = 256;
constexpr int kFreqOsr = 2;
constexpr int kTimeOsr = 2;
constexpr float kWidebandCalibrationDb = 26.0f;

struct CallsignHashEntry {
    char callsign[12];
    uint32_t hash;
};

struct DecodedLine {
    int snr_db;
    float dt_seconds;
    int audio_offset_hz;
    int candidate_score;
    std::string message_text;
};

CallsignHashEntry g_callsign_table[kCallsignHashtableSize];
int g_callsign_table_size = 0;
bool g_hash_table_ready = false;
std::mutex g_decoder_mutex;

void log_error(const char* message)
{
    __android_log_print(ANDROID_LOG_ERROR, kLogTag, "%s", message);
}

void hashtable_init()
{
    g_callsign_table_size = 0;
    std::memset(g_callsign_table, 0, sizeof(g_callsign_table));
    g_hash_table_ready = true;
}

void hashtable_cleanup(uint8_t max_age)
{
    for (int idx = 0; idx < kCallsignHashtableSize; ++idx)
    {
        if (g_callsign_table[idx].callsign[0] == '\0')
        {
            continue;
        }

        uint8_t age = static_cast<uint8_t>(g_callsign_table[idx].hash >> 24);
        if (age > max_age)
        {
            g_callsign_table[idx].callsign[0] = '\0';
            g_callsign_table[idx].hash = 0;
            g_callsign_table_size--;
        }
        else
        {
            g_callsign_table[idx].hash = ((static_cast<uint32_t>(age) + 1u) << 24) | (g_callsign_table[idx].hash & 0x3FFFFFu);
        }
    }
}

void hashtable_add(const char* callsign, uint32_t hash)
{
    const uint16_t hash10 = (hash >> 12) & 0x3FFu;
    int idx_hash = (hash10 * 23) % kCallsignHashtableSize;
    while (g_callsign_table[idx_hash].callsign[0] != '\0')
    {
        if (((g_callsign_table[idx_hash].hash & 0x3FFFFFu) == hash) &&
            (0 == std::strcmp(g_callsign_table[idx_hash].callsign, callsign)))
        {
            g_callsign_table[idx_hash].hash &= 0x3FFFFFu;
            return;
        }
        idx_hash = (idx_hash + 1) % kCallsignHashtableSize;
    }

    g_callsign_table_size++;
    std::strncpy(g_callsign_table[idx_hash].callsign, callsign, 11);
    g_callsign_table[idx_hash].callsign[11] = '\0';
    g_callsign_table[idx_hash].hash = hash;
}

bool hashtable_lookup(ftx_callsign_hash_type_t hash_type, uint32_t hash, char* callsign)
{
    const uint8_t hash_shift =
        (hash_type == FTX_CALLSIGN_HASH_10_BITS) ? 12 : ((hash_type == FTX_CALLSIGN_HASH_12_BITS) ? 10 : 0);
    const uint16_t hash10 = (hash >> (12 - hash_shift)) & 0x3FFu;
    int idx_hash = (hash10 * 23) % kCallsignHashtableSize;

    while (g_callsign_table[idx_hash].callsign[0] != '\0')
    {
        if (((g_callsign_table[idx_hash].hash & 0x3FFFFFu) >> hash_shift) == hash)
        {
            std::strcpy(callsign, g_callsign_table[idx_hash].callsign);
            return true;
        }
        idx_hash = (idx_hash + 1) % kCallsignHashtableSize;
    }

    callsign[0] = '\0';
    return false;
}

ftx_callsign_hash_interface_t g_hash_if = { hashtable_lookup, hashtable_add };

int waterfall_index(const ftx_waterfall_t* wf, int block, int time_sub, int freq_sub, int bin)
{
    return (block * wf->block_stride) + (time_sub * wf->freq_osr * wf->num_bins) + (freq_sub * wf->num_bins) + bin;
}

float waterfall_db_at(const ftx_waterfall_t* wf, int block, int time_sub, int freq_sub, int bin)
{
    if ((block < 0) || (block >= wf->num_blocks) || (time_sub < 0) || (time_sub >= wf->time_osr) ||
        (freq_sub < 0) || (freq_sub >= wf->freq_osr) || (bin < 0) || (bin >= wf->num_bins))
    {
        return -120.0f;
    }
    return WF_ELEM_MAG(wf->mag[waterfall_index(wf, block, time_sub, freq_sub, bin)]);
}

int estimate_snr_db(const monitor_t* mon, const ftx_candidate_t* cand)
{
    const ftx_waterfall_t* wf = &mon->wf;
    double signal_power = 0.0;
    double noise_power = 0.0;
    int signal_count = 0;
    int noise_count = 0;
    const int sync_starts[] = { 0, FT8_SYNC_OFFSET, FT8_SYNC_OFFSET * 2 };

    for (int sync_start : sync_starts)
    {
        for (int symbol = 0; symbol < FT8_LENGTH_SYNC; ++symbol)
        {
            const int block = cand->time_offset + sync_start + symbol;
            const int target_tone = kFT8_Costas_pattern[symbol];
            for (int tone = 0; tone < 8; ++tone)
            {
                const int bin = cand->freq_offset + tone;
                const float db = waterfall_db_at(wf, block, cand->time_sub, cand->freq_sub, bin);
                const double power = std::pow(10.0, db / 10.0);
                if (tone == target_tone)
                {
                    signal_power += power;
                    signal_count++;
                }
                else
                {
                    noise_power += power;
                    noise_count++;
                }
            }
        }
    }

    if ((signal_count == 0) || (noise_count == 0) || (noise_power <= 0.0))
    {
        return static_cast<int>(std::lround((cand->score * 0.5f) - 24.0f));
    }

    const double signal_avg = signal_power / signal_count;
    const double noise_avg = noise_power / noise_count;
    const double snr_bin_db = 10.0 * std::log10(signal_avg / noise_avg);
    const double snr_wideband_db = snr_bin_db - kWidebandCalibrationDb;
    return std::clamp(static_cast<int>(std::lround(snr_wideband_db)), -30, 20);
}

std::string sanitize_message(const char* text)
{
    std::string message = text ? text : "";
    std::replace(message.begin(), message.end(), '|', '/');
    message.erase(std::remove(message.begin(), message.end(), '\n'), message.end());
    message.erase(std::remove(message.begin(), message.end(), '\r'), message.end());
    return message;
}

std::vector<DecodedLine> decode_slot(const float* samples, int sample_count, int sample_rate, int max_iterations)
{
    std::vector<DecodedLine> output;
    if ((samples == nullptr) || (sample_count <= 0) || (sample_rate <= 0))
    {
        return output;
    }

    monitor_t mon;
    monitor_config_t config {};
    config.f_min = 200.0f;
    config.f_max = 3000.0f;
    config.sample_rate = sample_rate;
    config.time_osr = kTimeOsr;
    config.freq_osr = kFreqOsr;
    config.protocol = FTX_PROTOCOL_FT8;

    monitor_init(&mon, &config);
    for (int frame_pos = 0; frame_pos + mon.block_size <= sample_count; frame_pos += mon.block_size)
    {
        monitor_process(&mon, samples + frame_pos);
    }

    const ftx_waterfall_t* wf = &mon.wf;
    ftx_candidate_t candidate_list[kMaxCandidates];
    const int num_candidates = ftx_find_candidates(wf, kMaxCandidates, candidate_list, kMinScore);

    ftx_message_t decoded_messages[kMaxDecodedMessages];
    ftx_message_t* decoded_hashtable[kMaxDecodedMessages];
    std::memset(decoded_hashtable, 0, sizeof(decoded_hashtable));

    for (int idx = 0; idx < num_candidates; ++idx)
    {
        const ftx_candidate_t* cand = &candidate_list[idx];
        ftx_message_t message;
        ftx_decode_status_t status = {};
        if (!ftx_decode_candidate(wf, cand, max_iterations, &message, &status))
        {
            continue;
        }

        int idx_hash = message.hash % kMaxDecodedMessages;
        bool found_empty_slot = false;
        bool found_duplicate = false;
        do
        {
            if (decoded_hashtable[idx_hash] == nullptr)
            {
                found_empty_slot = true;
            }
            else if ((decoded_hashtable[idx_hash]->hash == message.hash) &&
                (0 == std::memcmp(decoded_hashtable[idx_hash]->payload, message.payload, sizeof(message.payload))))
            {
                found_duplicate = true;
            }
            else
            {
                idx_hash = (idx_hash + 1) % kMaxDecodedMessages;
            }
        } while (!found_empty_slot && !found_duplicate);

        if (!found_empty_slot)
        {
            continue;
        }

        std::memcpy(&decoded_messages[idx_hash], &message, sizeof(message));
        decoded_hashtable[idx_hash] = &decoded_messages[idx_hash];

        char text[FTX_MAX_MESSAGE_LENGTH] = {};
        ftx_message_offsets_t offsets = {};
        const ftx_message_rc_t unpack_status = ftx_message_decode(&message, &g_hash_if, text, &offsets);
        if (unpack_status != FTX_MESSAGE_RC_OK)
        {
            std::snprintf(text, sizeof(text), "Decode rc %d", static_cast<int>(unpack_status));
        }

        const float freq_hz =
            (mon.min_bin + cand->freq_offset + (static_cast<float>(cand->freq_sub) / wf->freq_osr)) / mon.symbol_period;
        const float time_sec =
            (cand->time_offset + (static_cast<float>(cand->time_sub) / wf->time_osr)) * mon.symbol_period;

        output.push_back(
            DecodedLine {
                estimate_snr_db(&mon, cand),
                time_sec,
                static_cast<int>(std::lround(freq_hz)),
                cand->score,
                sanitize_message(text),
            }
        );
    }

    monitor_free(&mon);
    hashtable_cleanup(10);

    std::sort(
        output.begin(),
        output.end(),
        [](const DecodedLine& left, const DecodedLine& right) {
            if (left.audio_offset_hz != right.audio_offset_hz)
            {
                return left.audio_offset_hz < right.audio_offset_hz;
            }
            return left.candidate_score > right.candidate_score;
        }
    );

    return output;
}

jobjectArray build_java_result(JNIEnv* env, const std::vector<DecodedLine>& lines)
{
    jclass string_class = env->FindClass("java/lang/String");
    if (string_class == nullptr)
    {
        return nullptr;
    }

    jobjectArray array = env->NewObjectArray(static_cast<jsize>(lines.size()), string_class, nullptr);
    if (array == nullptr)
    {
        return nullptr;
    }

    for (jsize index = 0; index < static_cast<jsize>(lines.size()); ++index)
    {
        const auto& line = lines[index];
        char buffer[256];
        std::snprintf(
            buffer,
            sizeof(buffer),
            "%d|%.2f|%d|%d|%s",
            line.snr_db,
            line.dt_seconds,
            line.audio_offset_hz,
            line.candidate_score,
            line.message_text.c_str()
        );
        jstring value = env->NewStringUTF(buffer);
        env->SetObjectArrayElement(array, index, value);
        env->DeleteLocalRef(value);
    }

    return array;
}

} // namespace

extern "C" JNIEXPORT jobjectArray JNICALL
Java_gridfox_android_NativeFt8Decoder_nativeDecodeSlotLines(
    JNIEnv* env,
    jobject /* thiz */,
    jfloatArray samples,
    jint sample_rate,
    jint max_iterations
)
{
    if (samples == nullptr)
    {
        return nullptr;
    }

    std::lock_guard<std::mutex> lock(g_decoder_mutex);
    if (!g_hash_table_ready)
    {
        hashtable_init();
    }

    const jsize sample_count = env->GetArrayLength(samples);
    jfloat* raw_samples = env->GetFloatArrayElements(samples, nullptr);
    if (raw_samples == nullptr)
    {
        log_error("JNI failed to acquire sample buffer");
        return nullptr;
    }

    const auto lines = decode_slot(
        raw_samples,
        static_cast<int>(sample_count),
        static_cast<int>(sample_rate),
        static_cast<int>(max_iterations)
    );

    env->ReleaseFloatArrayElements(samples, raw_samples, JNI_ABORT);
    return build_java_result(env, lines);
}
