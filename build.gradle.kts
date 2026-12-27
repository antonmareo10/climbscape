// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
}

// Keep heavy build outputs outside synced/backed-up folders when CLIMBSCAPE_BUILD_DIR is set.
System.getenv("CLIMBSCAPE_BUILD_DIR")?.let { base ->
    allprojects { layout.buildDirectory.set(file("$base/${project.name}")) }
}
