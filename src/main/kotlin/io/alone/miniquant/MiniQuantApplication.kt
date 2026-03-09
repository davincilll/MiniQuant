package io.alone.miniquant

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class MiniQuantApplication

fun main(args: Array<String>) {
    runApplication<MiniQuantApplication>(*args)
}
