package com.reveila.ai.forge

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.net.URLClassLoader
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.ToolProvider

actual object PlatformPluginCompiler {

    actual fun isCompilationSupported(): Boolean = try {
        ToolProvider.getSystemJavaCompiler() != null
    } catch (_: Throwable) {
        false
    }

    actual fun compilePackageAndSmokeTest(
        pluginId: String,
        className: String,
        sourceCode: String,
        stagingDirPath: String,
        smokeTestMethodName: String?,
        smokeTestArgs: List<Any?>,
        timeoutSeconds: Long
    ): PluginCompileResult {
        val compiler = try {
            ToolProvider.getSystemJavaCompiler()
        } catch (_: Throwable) {
            null
        }
            ?: return PluginCompileResult(
                success = false,
                diagnostics = listOf("JDK JavaCompiler is unavailable (running on a JRE without javac). Run Reveila on JDK 21+ to enable in-process plugin forging.")
            )

        val stagingDir = File(stagingDirPath, pluginId).apply { mkdirs() }
        val classesDir = File(stagingDir, "classes").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        val jarFile = File(stagingDir, "$pluginId.jar")

        val diagnostics = DiagnosticCollector<JavaFileObject>()
        val fileManager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)

        val sourceObject = object : SimpleJavaFileObject(
            URI.create("string:///" + className.replace('.', '/') + JavaFileObject.Kind.SOURCE.extension),
            JavaFileObject.Kind.SOURCE
        ) {
            override fun getCharContent(ignoreEncodingErrors: Boolean): CharSequence = sourceCode
        }

        val classpath = System.getProperty("java.class.path") ?: ""
        val options = mutableListOf(
            "-d", classesDir.absolutePath,
            "-parameters"
        )
        if (classpath.isNotBlank()) {
            options.add("-classpath")
            options.add(classpath)
        }

        val compiled = try {
            val task = compiler.getTask(null, fileManager, diagnostics, options, null, listOf(sourceObject))
            task.call() == true
        } finally {
            fileManager.close()
        }

        val diagMessages = diagnostics.diagnostics.map { d ->
            "[${d.kind}] Line ${d.lineNumber}: ${d.getMessage(null)}"
        }

        if (!compiled) {
            return PluginCompileResult(
                success = false,
                diagnostics = diagMessages.ifEmpty { listOf("Java compilation failed with unknown error.") }
            )
        }

        // Package compiled .class files into standard JAR
        try {
            packageJar(classesDir, jarFile)
        } catch (e: Exception) {
            return PluginCompileResult(
                success = false,
                diagnostics = listOf("Failed to package plugin JAR: ${e.message}")
            )
        }

        val sha256 = sha256Hex(jarFile)

        // Isolated smoke test in a disposable child-first URLClassLoader with strict timeout
        val (smokeOk, smokeMsg) = runIsolatedSmokeTest(
            jarFile = jarFile,
            className = className,
            methodName = smokeTestMethodName,
            args = smokeTestArgs,
            timeoutSeconds = timeoutSeconds
        )

        return PluginCompileResult(
            success = smokeOk,
            jarPath = jarFile.absolutePath,
            sha256 = sha256,
            diagnostics = if (smokeOk) diagMessages else diagMessages + listOf("Smoke test failed: $smokeMsg"),
            smokeTestPassed = smokeOk,
            smokeTestOutput = smokeMsg
        )
    }

    private fun packageJar(classesDir: File, jarFile: File) {
        JarOutputStream(FileOutputStream(jarFile)).use { jos ->
            classesDir.walkTopDown().filter { it.isFile }.forEach { file ->
                val entryName = file.relativeTo(classesDir).path.replace('\\', '/')
                jos.putNextEntry(JarEntry(entryName))
                file.inputStream().use { it.copyTo(jos) }
                jos.closeEntry()
            }
        }
    }

    private fun runIsolatedSmokeTest(
        jarFile: File,
        className: String,
        methodName: String?,
        args: List<Any?>,
        timeoutSeconds: Long
    ): Pair<Boolean, String> {
        val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "reveila-forge-smoketest").apply { isDaemon = true }
        }
        try {
            val future = executor.submit(Callable<Pair<Boolean, String>> {
                URLClassLoader(arrayOf(jarFile.toURI().toURL()), this::class.java.classLoader).use { loader ->
                    val clazz = loader.loadClass(className)
                    val instance = clazz.getDeclaredConstructor().newInstance()
                    if (methodName.isNullOrBlank()) {
                        return@Callable true to "Instantiated $className cleanly."
                    }
                    val method = clazz.methods.firstOrNull {
                        it.name == methodName && it.parameterCount == args.size
                    } ?: return@Callable false to "Smoke-test method '$methodName' with ${args.size} args not found on $className."
                    val result = method.invoke(instance, *args.toTypedArray())
                    true to "Invoked $className.$methodName() -> ${result?.toString()?.take(200) ?: "null"}"
                }
            })
            return future.get(timeoutSeconds.coerceAtLeast(1L), TimeUnit.SECONDS)
        } catch (e: Exception) {
            val root = e.cause ?: e
            return false to "${root::class.simpleName}: ${root.message}"
        } finally {
            executor.shutdownNow()
        }
    }

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
