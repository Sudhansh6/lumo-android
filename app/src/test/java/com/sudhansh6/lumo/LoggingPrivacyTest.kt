package com.sudhansh6.lumo

import java.io.File
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtStringTemplateEntryWithExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoggingPrivacyTest {
    @Test fun applicationAndGenUiSourcesUseOnlyTheMetadataChannel() {
        val src = listOf(File("src"), File("app/src")).first { File(it, "main").isDirectory }
        val failures = mutableListOf<String>()
        withParser { parser ->
            src.walkTopDown().filter { file ->
                val sourceSet = file.relativeTo(src).invariantSeparatorsPath.substringBefore('/')
                file.isFile && file.extension in setOf("kt", "java") && !sourceSet.startsWith("test") && !sourceSet.startsWith("androidTest")
            }.forEach { file ->
                val path = file.relativeTo(src).invariantSeparatorsPath
                val text = file.readText()
                if (path == "main/java/com/sudhansh6/lumo/LumoLog.kt") return@forEach
                val violations = if (file.extension == "kt") scanKotlin(parser, text) else
                    JAVA_SINK.findAll(text).map { it.range.first to "use LumoLog instead" }.toList()
                violations.forEach { (offset, message) -> failures += "$path:${text.take(offset).count { it == '\n' } + 1}: $message" }
            }
        }
        // Vendored third-party bundles are unmodified and pinned by hash in SECURITY_AUDIT.md; only Lumo's own code is scanned.
        File(src, "main/assets/genui").walkTopDown().onEnter { it.name != "vendor" }.filter { it.isFile && it.extension in setOf("html", "js", "mjs") }.forEach { file ->
            if (CONSOLE.containsMatchIn(file.readText())) failures += "${file.relativeTo(src)}: console output is forbidden"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun catchesAliasesStdoutStackTracesAndContentTemplates() = withParser { parser ->
        val fixture = """
            import android.util.Log as AndroidLog
            import kotlin.io.println as emit
            fun check(opaque: GuardedText, @LogContent raw: String) {
                AndroidLog.i("tag", "message")
                emit("message")
                System.err.append("message")
                IllegalStateException().printStackTrace()
                val copy = opaque
                val a = "${'$'}copy"
                val b = "${'$'}{opaque.value}"
                val c = "${'$'}raw"
                val d = "literal ${'$'}{1 + 2}"
                val e = "\${'$'}opaque is escaped"
                // println("comment")
            }
        """.trimIndent()
        val failures = scanKotlin(parser, fixture)
        assertEquals(9, failures.size)
        assertEquals(3, failures.count { it.second == CONTENT_TEMPLATE })
    }

    @Test fun crashReportOmitsMessagesCausesSuppressedAndExternalFrames() {
        val failure = IllegalStateException("private-message", Exception("private-cause"))
        failure.addSuppressed(Exception("private-suppressed"))
        failure.stackTrace = arrayOf(
            StackTraceElement("com.sudhansh6.lumo.Sample", "run", "private-file", 42),
            StackTraceElement("external.Sample", "run", "External.java", 6),
        )
        val report = LumoCrashHandler.metadata(failure)
        assertEquals("java.lang.IllegalStateException\ncom.sudhansh6.lumo.Sample.run:42\n", report)
        assertFalse(report.contains("private-"))
    }

    private fun scanKotlin(parser: KtPsiFactory, text: String): List<Pair<Int, String>> {
        val file = parser.createFile(text)
        val violations = mutableListOf<Pair<Int, String>>()
        val aliases = file.importDirectives.filter { isLoggingImport(it.importPath?.pathStr.orEmpty()) }
            .mapNotNull { it.aliasName }.toSet()
        val declarations = file.collectDescendantsOfType<KtCallableDeclaration>()
        val contentNames = declarations.filter { declaration ->
            CONTENT_TYPES.containsMatchIn(declaration.typeReference?.text.orEmpty()) ||
                declaration.annotationEntries.any { it.shortName?.asString() == "LogContent" }
        }.mapNotNullTo(mutableSetOf()) { it.name }
        // Also catch simple inferred copies, without requiring Android or compiler symbol resolution.
        val copies = file.collectDescendantsOfType<org.jetbrains.kotlin.psi.KtProperty>()
        do {
            val before = contentNames.size
            copies.filter { (it.initializer as? KtNameReferenceExpression)?.getReferencedName() in contentNames }
                .mapNotNullTo(contentNames) { it.name }
        } while (before != contentNames.size)
        file.accept(object : KtTreeVisitorVoid() {
            override fun visitImportDirective(importDirective: KtImportDirective) {
                if (isLoggingImport(importDirective.importPath?.pathStr.orEmpty())) {
                    violations += importDirective.textOffset to "use LumoLog instead of logging imports"
                }
            }

            override fun visitDotQualifiedExpression(expression: org.jetbrains.kotlin.psi.KtDotQualifiedExpression) {
                if ((expression.receiverExpression as? KtNameReferenceExpression)?.getReferencedName() == "System" &&
                    (expression.selectorExpression as? KtNameReferenceExpression)?.getReferencedName() in setOf("out", "err")
                ) violations += expression.textOffset to "use LumoLog instead of standard output/error"
                super.visitDotQualifiedExpression(expression)
            }

            override fun visitSimpleNameExpression(expression: org.jetbrains.kotlin.psi.KtSimpleNameExpression) {
                if ((expression.getReferencedName() in RAW_NAMES || expression.getReferencedName() in aliases) &&
                    generateSequence(expression.parent) { it.parent }.none { it is KtImportDirective }
                ) violations += expression.textOffset to "use LumoLog instead of raw logging"
                super.visitSimpleNameExpression(expression)
            }

            override fun visitStringTemplateExpression(expression: org.jetbrains.kotlin.psi.KtStringTemplateExpression) {
                expression.entries.filterIsInstance<KtStringTemplateEntryWithExpression>().forEach { entry ->
                    val value = entry.expression ?: return@forEach
                    val names = value.collectDescendantsOfType<KtNameReferenceExpression>() + listOfNotNull(value as? KtNameReferenceExpression)
                    if (names.any { it.getReferencedName() in contentNames } || CONTENT_TYPES.containsMatchIn(value.text)) {
                        violations += entry.textOffset to CONTENT_TEMPLATE
                    }
                }
                super.visitStringTemplateExpression(expression)
            }
        })
        return violations.distinct()
    }

    private fun withParser(block: (KtPsiFactory) -> Unit) {
        val disposable = Disposer.newDisposable()
        try {
            val env = KotlinCoreEnvironment.createForProduction(disposable, CompilerConfiguration(), EnvironmentConfigFiles.JVM_CONFIG_FILES)
            block(KtPsiFactory(env.project, markGenerated = false))
        } finally {
            Disposer.dispose(disposable)
        }
    }

    private fun isLoggingImport(path: String) = path.startsWith("android.util.Log.") || path in setOf(
        "android.util.*", "android.util.Log", "kotlin.io.*", "kotlin.io.print", "kotlin.io.println",
        "java.lang.System.out", "java.lang.System.err",
    )

    private companion object {
        val RAW_NAMES = setOf("print", "println", "printStackTrace", "Log")
        val JAVA_SINK = Regex("""\bandroid\s*\.\s*util\s*\.\s*(?:Log|\*)|\b(?:println|printStackTrace)\b|\bSystem\s*\.\s*(?:out|err)\b""")
        val CONSOLE = Regex("""\bconsole\s*(?:\?\.)?\s*[.\[]|\bconsole\s*\?\.\s*\w""")
        val CONTENT_TYPES = Regex("""\b(?:GuardedText|PrivateText|SensitiveText|ContentText|UserContent|PrivacyContent)\b""")
        const val CONTENT_TEMPLATE = "content-typed interpolation is forbidden; convert to safe metadata explicitly"
    }
}
