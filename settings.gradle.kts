pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "GridFox"

include(":app")
include(":rtlsdr")
include(":sdrdrivertools")

project(":rtlsdr").projectDir = file("vendor/rtl_tcp_andro_ref/rtlsdr")
project(":sdrdrivertools").projectDir = file("vendor/rtl_tcp_andro_ref/sdrdrivertools")
