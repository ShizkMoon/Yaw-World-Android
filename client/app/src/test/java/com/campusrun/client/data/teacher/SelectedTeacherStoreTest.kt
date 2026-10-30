package com.campusrun.client.data.teacher

import com.campusrun.client.data.model.Teacher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The binding is promised to survive a restart, so the store must write through on every change
 * and rehydrate from storage at construction time.
 */
class SelectedTeacherStoreTest {
    private val teacher = Teacher(
        id = "t-lin-zhixia",
        name = "林知夏",
        title = "副教授",
        department = "体育学院 · 田径教研室",
        campus = "东湖校区",
        rating = 4.9,
        sessionCount = 286,
        tags = listOf("配速稳定", "夜跑"),
        classId = 101,
        teacherMid = 1001,
        isDemo = true,
    )

    @Test
    fun selectionSurvivesANewStoreInstanceOverTheSameStorage() {
        val storage = InMemoryBindingStorage()

        SelectedTeacherStore(storage).select(teacher.copy(isBound = true))

        val restored = SelectedTeacherStore(storage).selected.value
        assertEquals("林知夏", restored?.name)
        assertEquals("t-lin-zhixia", restored?.id)
        assertEquals(1001, restored?.teacherMid)
        assertEquals(listOf("配速稳定", "夜跑"), restored?.tags)
        assertTrue(restored?.isBound == true)
    }

    @Test
    fun clearRemovesThePersistedBinding() {
        val storage = InMemoryBindingStorage()
        SelectedTeacherStore(storage).select(teacher)

        SelectedTeacherStore(storage).clear()

        assertNull(SelectedTeacherStore(storage).selected.value)
    }

    @Test
    fun corruptPersistedJsonReadsAsUnboundInsteadOfCrashing() {
        val storage = InMemoryBindingStorage("not json at all")

        assertNull(SelectedTeacherStore(storage).selected.value)
    }

    @Test
    fun storeWithoutStorageStillWorksInMemory() {
        // Existing unit-test wiring constructs the store with no Android Context.
        val store = SelectedTeacherStore()

        store.select(teacher)
        assertEquals("林知夏", store.selected.value?.name)

        store.clear()
        assertNull(store.selected.value)
    }

    private class InMemoryBindingStorage(var value: String? = null) : TeacherBindingStorage {
        override fun read(): String? = value

        override fun write(json: String) {
            value = json
        }

        override fun clear() {
            value = null
        }
    }
}
