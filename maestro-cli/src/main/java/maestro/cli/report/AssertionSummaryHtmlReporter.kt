package maestro.cli.report

import kotlinx.html.*
import kotlinx.html.stream.appendHTML
import maestro.cli.model.TestExecutionSummary
import okio.Sink
import okio.buffer
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class AssertionSummaryHtmlReporter {

    fun report(summary: TestExecutionSummary, out: Sink) {
        val bufferedOut = out.buffer()
        bufferedOut.writeUtf8(buildHtml(summary))
        bufferedOut.close()
    }

    // Assertion step descriptions always begin with "Assert" (after the "N. " prefix).
    private fun isAssertion(description: String): Boolean {
        val stripped = description.substringAfter(". ").trim()
        return stripped.startsWith("Assert", ignoreCase = true)
    }

    private fun buildHtml(summary: TestExecutionSummary): String {
        data class AssertionRow(
            val description: String,
            val status: String,
            val duration: String,
            val flowName: String,
        )

        val allAssertions = summary.suites.flatMap { suite ->
            suite.flows.flatMap { flow ->
                flow.steps
                    .filter { isAssertion(it.description) }
                    .map { AssertionRow(it.description, it.status, it.duration, flow.name) }
            }
        }

        val totalPassed  = allAssertions.count { it.status == "COMPLETED" }
        val totalFailed  = allAssertions.count { it.status == "FAILED" }
        val totalWarned  = allAssertions.count { it.status == "WARNED" }
        val totalSkipped = allAssertions.count { it.status == "SKIPPED" }
        val total        = allAssertions.size

        val generatedAt = LocalDateTime.now()
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

        return buildString {
            appendHTML().html {
                head {
                    title { +"Assertion Summary — Maestro" }
                    link(
                        rel = "stylesheet",
                        href = "https://cdn.jsdelivr.net/npm/bootstrap@5.3.3/dist/css/bootstrap.min.css"
                    )
                    style {
                        unsafe {
                            +"""
                            body { background:#f8f9fa; }
                            .summary-number { font-size: 2rem; font-weight: 700; }
                            """.trimIndent()
                        }
                    }
                }
                body {
                    div(classes = "container py-4") {

                        // ── Header ──────────────────────────────────────────
                        h2(classes = "mb-0") { +"Assertion Summary" }
                        p(classes = "text-muted mb-4 small") { +"Generated: $generatedAt" }

                        // ── Summary cards ────────────────────────────────────
                        div(classes = "row g-3 mb-4") {
                            listOf(
                                Triple("Total",   total.toString(),        "bg-primary"),
                                Triple("Passed",  totalPassed.toString(),  "bg-success"),
                                Triple("Failed",  totalFailed.toString(),  "bg-danger"),
                                Triple("Warned",  totalWarned.toString(),  "bg-warning text-dark"),
                                Triple("Skipped", totalSkipped.toString(), "bg-secondary"),
                            ).forEach { (label, value, color) ->
                                div(classes = "col-6 col-sm-4 col-md-2") {
                                    div(classes = "card text-white $color h-100") {
                                        div(classes = "card-body text-center py-3") {
                                            div(classes = "summary-number") { +value }
                                            div(classes = "small mt-1") { +label }
                                        }
                                    }
                                }
                            }
                        }

                        if (allAssertions.isEmpty()) {
                            div(classes = "alert alert-info") {
                                +"No assertion steps found in this test run. Make sure your flows contain assertVisible / assertCondition commands."
                            }
                        } else {
                            // ── Per-flow breakdown ───────────────────────────
                            summary.suites.forEach { suite ->
                                suite.flows.forEach { flow ->
                                    val flowAssertions = flow.steps.filter { isAssertion(it.description) }
                                    if (flowAssertions.isEmpty()) return@forEach

                                    val flowPassed = flowAssertions.count { it.status == "COMPLETED" }
                                    val flowFailed = flowAssertions.count { it.status == "FAILED" }
                                    val headerColor = if (flowFailed > 0) "bg-danger text-white" else "bg-success text-white"
                                    val badgeText = "$flowPassed passed  •  $flowFailed failed"

                                    div(classes = "card mb-3 shadow-sm") {
                                        div(classes = "card-header d-flex justify-content-between align-items-center $headerColor") {
                                            span(classes = "fw-semibold") { +flow.name }
                                            span(classes = "small opacity-75") { +badgeText }
                                        }
                                        table(classes = "table table-sm table-hover mb-0") {
                                            thead(classes = "table-light") {
                                                tr {
                                                    th(classes = "ps-3") { +"#" }
                                                    th { +"Assertion" }
                                                    th { +"Result" }
                                                    th { +"Duration" }
                                                }
                                            }
                                            tbody {
                                                flowAssertions.forEachIndexed { idx, step ->
                                                    tr {
                                                        td(classes = "ps-3 text-muted") { +"${idx + 1}" }
                                                        td { +step.description }
                                                        td {
                                                            when (step.status) {
                                                                "COMPLETED" -> span(classes = "badge bg-success")   { +"PASSED"  }
                                                                "FAILED"    -> span(classes = "badge bg-danger")    { +"FAILED"  }
                                                                "WARNED"    -> span(classes = "badge bg-warning text-dark") { +"WARNED"  }
                                                                "SKIPPED"   -> span(classes = "badge bg-secondary") { +"SKIPPED" }
                                                                else        -> span(classes = "badge bg-light text-dark")   { +step.status }
                                                            }
                                                        }
                                                        td(classes = "text-muted small") { +step.duration }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    script(
                        src = "https://cdn.jsdelivr.net/npm/bootstrap@5.3.3/dist/js/bootstrap.bundle.min.js",
                        content = ""
                    )
                }
            }
        }
    }
}
