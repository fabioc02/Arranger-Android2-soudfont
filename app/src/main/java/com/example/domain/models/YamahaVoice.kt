package com.example.domain.models

data class YamahaVoice(
    val category: String,
    val name: String,
    val msb: Int,
    val lsb: Int,
    val pc: Int // 1-128 or 0-127?
) {
    constructor(name: String, msb: Int, lsb: Int, pc: Int) : this("Drum Kit", name, msb, lsb, pc)

    fun toDbVoice(): com.example.YamahaVoice = com.example.YamahaVoice(name, msb, lsb, pc)
}
