plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}

tasks.register("unitTest") {
    group = "verification"
    description = "Runs JVM unit tests and Android debug unit tests across all modules."
    dependsOn(
        ":core:model:test",
        ":core:safety:test",
        ":core:llm:test",
        ":core:mcp:test",
        ":core:agent:test",
        ":core:data:testDebugUnitTest",
        ":automation:testDebugUnitTest",
        ":app:testDebugUnitTest",
    )
}
