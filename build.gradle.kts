import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "dev.diffmap"
version = providers.gradleProperty("pluginVersion").get()

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    intellijPlatform {
        intellijIdea(providers.gradleProperty("platformVersion"))
        bundledPlugin("com.intellij.modules.jcef")
        bundledPlugin("com.intellij.java")
        bundledPlugin("org.jetbrains.kotlin")
        bundledPlugin("org.intellij.groovy")
        bundledPlugin("JavaScript")
        bundledPlugin("Git4Idea")
        // Part of the IDE, and only used to know when a project is still being loaded. Nothing of them is in our ZIP.
        bundledPlugin("com.intellij.gradle")
        bundledPlugin("org.jetbrains.idea.maven")
        // JetBrains' free Python plugin, 80 MB. IntelliJ IDEA does not bundle it. It is only compiled and tested against, and is
        // not part of our ZIP. Marketplace lists it under the JetBrains user agreement.
        plugin("PythonCore", providers.gradleProperty("pythonPluginVersion").get())
        testFramework(TestFrameworkType.Platform)
        testFramework(TestFrameworkType.Plugin.Java)
        pluginVerifier()
    }
    testImplementation("junit:junit:4.13.2")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
        // 2025.3 ships Kotlin 2.2, so newer library features would be missing at run time.
        languageVersion = KotlinVersion.KOTLIN_2_2
        apiVersion = KotlinVersion.KOTLIN_2_2
        // Otherwise our classes would override every default method of the IDE interfaces they implement.
        jvmDefault = JvmDefaultMode.NO_COMPATIBILITY
    }
}

// --- C# in Rider ----------------------------------------------------------------------------------

/**
 * Rider reads C# in a .NET program, so C# has two halves: `src/rider` for the IDE and `rider` for that program. Both are
 * compiled against an installed Rider. Its build kit would be a download of more than 800 MB.
 */
val withRider = !providers.gradleProperty("withoutRider").isPresent
val riderHome = providers.gradleProperty("riderHome").getOrElse("/Applications/Rider.app/Contents")

val rider: SourceSet = sourceSets.create("rider") { java.setSrcDirs(emptyList<File>()) }
kotlin.target.compilations.named("rider") { associateWith(kotlin.target.compilations["main"]) }
dependencies {
    "riderCompileOnly"(fileTree("$riderHome/lib") { include("*.jar") })
}

val checkRider = tasks.register("checkRider") {
    val home = file(riderHome)
    val needed = providers.gradleProperty("riderVersion").get()
    doLast {
        val info = home.walkTopDown().maxDepth(2).firstOrNull { it.name == "product-info.json" }?.readText().orEmpty()
        val found = Regex("\"version\": \"([^\"]+)\"").find(info)?.groupValues?.get(1)
        check(found != null && (found == needed || found.startsWith("$needed."))) {
            "Rider $needed is needed to build the C# part of DiffMap, and ${found?.let { "$it is" } ?: "none is"} in $home. " +
                "Set riderHome in gradle.properties, or add -PwithoutRider to leave out C#."
        }
    }
}

val buildCSharp = tasks.register<Exec>("buildCSharp") {
    description = "Compiles the half of the C# support that runs in Rider's own program."
    dependsOn(checkRider)
    inputs.files(fileTree("rider") { exclude("bin", "obj") }).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files("$riderHome/Resources/product-info.json", "$riderHome/product-info.json").optional()
    outputs.dir(layout.buildDirectory.dir("rider/out"))
    environment("DOTNET_CLI_TELEMETRY_OPTOUT", "1")
    environment("DOTNET_NOLOGO", "1")
    environment("PATH", System.getenv("PATH").orEmpty() + File.pathSeparator + "/usr/local/share/dotnet")
    commandLine("dotnet", "build", "rider/DiffMap.CSharp.csproj", "-c", "Release", "-v", "quiet", "-p:RiderLibraries=$riderHome/lib/ReSharperHost")
}

if (withRider) {
    tasks.named("compileRiderKotlin") { dependsOn(checkRider) }
    val riderJar = tasks.register<Jar>("riderJar") {
        archiveClassifier = "rider"
        from(rider.output)
        // The IntelliJ plugin adds it to every jar, and a ZIP may hold only one.
        exclude("META-INF/plugin.xml")
    }
    tasks.prepareSandbox {
        from(riderJar) { into("${pluginName.get()}/lib") }
        from(buildCSharp) { into("${pluginName.get()}/dotnet") }
    }
}

// --- The map page ---------------------------------------------------------------------------------

/** Finds Node.js, because an IDE opened from the Dock does not see the PATH a terminal sets up. */
val nodeBin: Provider<String> = providers.gradleProperty("nodeBin").orElse(provider {
    val onPath = System.getenv("PATH").orEmpty().split(File.pathSeparator).map(::File)
    val installed = File(System.getProperty("user.home"), ".nvm/versions/node").listFiles().orEmpty()
        .sortedByDescending { it.name }.map { it.resolve("bin") }
    (onPath + installed + File("/opt/homebrew/bin") + File("/usr/local/bin"))
        .firstOrNull { it.resolve("node").canExecute() }?.path
        ?: error("Node.js 20 or later is needed to build the map page. Set nodeBin in gradle.properties to its bin folder.")
})

fun Exec.runInWeb(vararg command: String) {
    workingDir = file("web")
    val bin = nodeBin.get()
    environment("PATH", bin + File.pathSeparator + System.getenv("PATH").orEmpty())
    commandLine(listOf("$bin/${command.first()}") + command.drop(1))
}

val installWeb = tasks.register<Exec>("installWeb") {
    description = "Installs the exact web tool versions from package-lock.json."
    inputs.files("web/package.json", "web/package-lock.json")
    outputs.file("web/node_modules/.package-lock.json")
    runInWeb("npm", "ci", "--no-fund", "--no-audit")
}

val webOutput = layout.buildDirectory.dir("web")
val buildWeb = tasks.register<Exec>("buildWeb") {
    description = "Bundles the map into one self-contained page."
    dependsOn(installWeb)
    inputs.files("web/build.mjs", "web/package-lock.json").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("web/src").withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(webOutput)
    runInWeb("node", "build.mjs", "--out", webOutput.get().asFile.path)
}

val checkWeb = tasks.register<Exec>("checkWeb") {
    group = "verification"
    description = "Checks the types of the map page."
    dependsOn(installWeb)
    runInWeb("npm", "run", "check")
}

val testWeb = tasks.register<Exec>("testWeb") {
    group = "verification"
    description = "Runs the layout tests."
    dependsOn(installWeb)
    runInWeb("npm", "test")
}

/** The tests build a Git repository from the sample project. */
fun Test.useSamples() {
    inputs.dir("samples").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("src/test/resources").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("diffmap.samples", file("samples").path)
    systemProperty("diffmap.testData", file("src/test/resources").path)
}
// It adds a folder of its own to Python's, and has the same trouble finding it in tests as described below.
tasks.prepareTestSandbox { disabledPlugins.add("intellij.jupyter") }
tasks.test {
    useSamples()
    // Tests load every plugin with one class loader, so in 2025.3 the Python plugin cannot tell where its own files are.
    systemProperty("idea.python.helpers.path", file(".intellijPlatform/sandbox/diffmap/IU-${providers.gradleProperty("platformVersion").get()}/plugins-test/python-ce/helpers").path)
}

sourceSets.main { resources.srcDir(files(webOutput).builtBy(buildWeb)) }
tasks.processResources { from(listOf("LICENSE", "THIRD-PARTY-NOTICES.md")) { into("META-INF") } }
tasks.check { dependsOn(checkWeb, testWeb) }

// --- The plugin -----------------------------------------------------------------------------------

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "253.29346"
            untilBuild = provider { null }
        }
    }
    // For a release. The key stays outside this repository, and without these the ZIP is built unsigned.
    signing {
        certificateChainFile = layout.file(providers.environmentVariable("DIFFMAP_CERTIFICATE_FILE").map(::File))
        privateKeyFile = layout.file(providers.environmentVariable("DIFFMAP_KEY_FILE").map(::File))
        password = providers.environmentVariable("DIFFMAP_KEY_PASSWORD")
    }
    pluginVerification {
        ides {
            create(IntelliJPlatformType.IntellijIdea, providers.gradleProperty("platformVersion"))
            providers.gradleProperty("localIde").orNull?.let { local(file(it)) }
        }
    }
}

/** Shows the Swing tree, as if the IDE had no web browser. */
intellijPlatformTesting.runIde.register("runIdeWithoutBrowser") {
    task { systemProperty("ide.browser.jcef.enabled", "false") }
}

/** Runs and tests the plugin in an IDE that is already installed: -PlocalIde="/Applications/IntelliJ IDEA.app". */
providers.gradleProperty("localIde").orNull?.let { path ->
    intellijPlatformTesting.runIde.register("runLocalIde") { localPath = file(path) }
    intellijPlatformTesting.testIde.register("testLocalIde") {
        localPath = file(path)
        testFrameworks(TestFrameworkType.Platform, TestFrameworkType.Plugin.Java)
        // The Python plugin has to be made for the same IDE build.
        plugins { plugin("PythonCore", providers.gradleProperty("localPythonPluginVersion").get()) }
        task {
            useSamples()
            // Without a matching test framework, tests that need the IDE are skipped without a word.
            val results = reports.junitXml.outputLocation
            doLast {
                check(results.file("TEST-dev.diffmap.SampleProjectTest.xml").get().asFile.exists()) { "The IDE tests did not run." }
            }
        }
    }
}

// Without this the verifier downloads unrelated Marketplace plugins.
tasks.verifyPlugin {
    offline = true
    // Verifier 1.411 does not see all of the Version Control plugin that 2026.2 split off, so it cannot find the parent of
    // the Git plugin's own GitRepository class. Only that package is ignored. DiffMap uses one listener from it, which
    // the check for 2025.3.1 does see. The lines in the file start with the plugin's id.
    // `testLocalIde` runs the same code inside the real IDE.
    ignoredProblemsFile = file("gradle/verifier-ignored.txt")
}
