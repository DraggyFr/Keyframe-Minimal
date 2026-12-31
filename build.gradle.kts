plugins {
    id("org.polyfrost.mod")
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
}

val isOrnithe = sc.current.version == "1.8.9"

polyfrost {
    if (sc.current.version != "1.21.4") oneconfig()
    classTweaker = "keyframe.accesswidener"
    lint {
        javaWarningsAsErrors = false
        kotlinWarningsAsErrors = false
    }
    modJson {
        onlyOn("fabric") {
            if (!isOrnithe) depends("fabric-api", ">=${polyfrost.prop("deps.fabric_api")}")
            entrypoint("voicechat", "org.polyfrost.keyframe.recording.SimpleVoiceChat")
        }
    }
}

// The MixinSquared dependency is resolved by the generated version subprojects,
// not by the root project. Keep its repository declaration in that same scope and
// make the documented mirrors exclusive so Gradle never selects the failing origin.
subprojects {
    if (name == "1.21.4-fabric") {
        repositories {
            exclusiveContent {
                forRepository { maven("https://api.modrinth.com/maven") { name = "Modrinth1214" } }
                filter { includeGroup("maven.modrinth") }
            }
            exclusiveContent {
                forRepository { maven("https://redirector.kotlinlang.org/maven/compose-dev") { name = "KotlinComposeDev1214" } }
                filter { includeGroupAndSubgroups("org.jetbrains") }
            }
        }
    }
    repositories {
        exclusiveContent {
            forRepositories(
                maven("https://repo.polyfrost.cc/releases") { name = "PolyfrostMixinSquaredMirror" },
                maven("https://maven.enjarai.dev/mirrors") { name = "MixinSquaredMirror" }
            )
            filter { includeGroup("com.github.bawnorton.mixinsquared") }
        }
    }
}

repositories {
    exclusiveContent {
        forRepository { maven("https://maven.maxhenkel.de/repository/public") { name = "MaxHenkel" } }
        filter { includeGroup("de.maxhenkel.voicechat") }
    }
}

dependencies {
    if (sc.current.version == "1.21.4") {
        // OneConfig 1.10.3 and PolyCompose 3.1.3 both publish Minecraft 1.21.4 builds.
        modImplementation("maven.modrinth:AibBIVmj:tHeJiu68")
        modImplementation("maven.modrinth:eHe8QhtD:FrKj2S0B")

        listOf("config", "config-impl", "events", "hud", "internal",
            "notifications", "ui", "utils")
            .forEach { module ->
                implementation("org.polyfrost.oneconfig:$module:${polyfrost.prop("deps.oneconfig_api")}")
            }
        // This small compatibility API keeps its own fixed version in OneConfig.
        implementation("org.polyfrost.oneconfig:mod-toggles:1.0.0")

        // The Minecraft-agnostic API is published separately from the PolyCompose mod jar.
        implementation("org.polyfrost:polycompose-core:${polyfrost.prop("deps.polycompose")}")

        // Make MixinSquared's TargetHandler available to javac and its annotation-processing path.
        compileOnly("com.github.bawnorton.mixinsquared:mixinsquared-common:0.3.7")
        annotationProcessor("com.github.bawnorton.mixinsquared:mixinsquared-common:0.3.7")
    }

    if (isOrnithe) {
        modCompileOnly("maven.modrinth:argentum:${polyfrost.prop("deps.argentum")}")
        compileOnly("org.embeddedt.celeritas:celeritas-common:${polyfrost.prop("deps.celeritas")}") { isTransitive = false }
    } else {
        compileOnly("de.maxhenkel.voicechat:voicechat-api:2.6.20")
    }

    if (sc.current.parsed >= "1.21.11") modCompileOnly("maven.modrinth:better-screens:${polyfrost.prop("deps.better_screens")}")
    if (sc.current.parsed >= "1.21.11") modCompileOnly("maven.modrinth:yacl:${polyfrost.prop("deps.yacl")}")

    implementation(include("io.github.jaredmdobson:concentus:1.0.2")!!)
    compileOnly("org.jspecify:jspecify:1.0.0")

    testImplementation(kotlin("test"))
    testCompileOnly(kotlin("test-junit5"))
}
