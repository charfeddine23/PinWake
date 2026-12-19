package com.example.util.diagnostics

enum class DiagnosticSeverity {
    CRASH,
    FREEZE,
    EXIT,
    ERROR,
    EVENT
}

data class DiagnosticEntry(
    val id: String,
    val timestampMs: Long,
    val severity: DiagnosticSeverity,
    val tag: String,
    val screen: String,
    val message: String,
    val details: String
)

data class DiagnosticSnapshot(
    val entries: List<DiagnosticEntry>,
    val breadcrumbs: List<String>,
    val deviceSummary: String,
    val totalActionableCount: Int,
    val crashCount: Int,
    val freezeCount: Int,
    val exitCount: Int,
    val errorCount: Int,
    val eventCount: Int
)
