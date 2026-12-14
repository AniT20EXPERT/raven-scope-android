package com.ravenscope.app

data class Sample(
    val ts: Double = System.currentTimeMillis() / 1000.0,
    val links: MutableMap<String, Double> = LinkedHashMap(),
    val ssids: MutableMap<String, String> = LinkedHashMap(),
    var primary: String? = null,
    val unit: String = "dBm"
)

interface CaptureBackend {
    val name: String
    val description: String
    val quantity: String
    fun read(): Sample?
    fun close() {}
}
