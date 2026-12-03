package com.netz.notifix

import org.junit.Assert.assertEquals
import org.junit.Test

class DebloatListRepositoryTest {
    @Test
    fun parse_keepsUdaClassificationAndLabels() {
        val entries = DebloatListRepository.parse(
            """{"com.example.app":{"list":"Oem","description":"Optional app","dependencies":["com.example.dependency"],"neededBy":["com.example.consumer"],"labels":["ads","tracking"],"removal":"Advanced"}}""",
        )

        assertEquals(
            DebloatEntry(
                id = "com.example.app",
                list = "Oem",
                description = "Optional app",
                removal = "Advanced",
                labels = listOf("ads", "tracking"),
                dependencies = listOf("com.example.dependency"),
                neededBy = listOf("com.example.consumer"),
            ),
            entries.single(),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun parse_rejectsInvalidPackageNames() {
        DebloatListRepository.parse(
            """{"com.example;rm":{"list":"Oem","description":"bad","labels":[],"removal":"Unsafe"}}""",
        )
    }
}
