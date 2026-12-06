package org.alkaline.taskbrain.dsl

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskAttributesTest {
    // Every TaskAttrs field has a TaskAttribute entry (web enforces this at compile time).
    @Test fun everyTaskAttrsFieldHasAnEntry() {
        val fields = TaskAttrs::class.java.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
        assertEquals(fields.size, TaskAttribute.entries.size)
        val probe = org.alkaline.taskbrain.dsl.runtime.values.StringVal("x")
        for (attribute in TaskAttribute.entries) {
            val set = attribute.with(TaskAttrs(), probe)
            assertEquals(attribute.key, probe, attribute.get(set))
            assertEquals(attribute.key, 1, fields.count { f -> f.isAccessible = true; f.get(set) != null })
        }
    }
}
