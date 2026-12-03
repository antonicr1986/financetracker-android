// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    // Solo fija la version de Kotlin (KGP) que usa el Kotlin integrado de AGP 9
    alias(libs.plugins.kotlin.android) apply false
}