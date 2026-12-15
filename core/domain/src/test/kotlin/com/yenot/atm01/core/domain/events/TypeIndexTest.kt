package com.yenot.atm01.core.domain.events

import org.junit.Assert.*
import org.junit.Test

class TypeIndexTest {
    @Test fun catalogAndFactory() {
        assertEquals(2793, designs.size)
        assertTrue(EventOptions().valid())
        assertEquals(10, EventOptions.factory.size)
        assertTrue(EventOptions.factory.flatMap { it.values }.filterNot { '-' in it }.all { it in designs })
        for (q in listOf("747","a380","ил-76","boeing","A388")) assertTrue(types.any { it.matches(q) })
        assertEquals(8,types.filter { it.matches("747") && it.maker == "Boeing" }.sumOf { it.codes.size })
    }
    @Test fun lookupDoesNotChangeExactRules() {
        val sample = Family("fixture","Boeing","747 family",setOf("T741","T742"),"Passenger")
        assertTrue(sample.matches("747") && sample.matches("boE") && sample.matches("t74"))
        val selected = EventOptions().select(sample,sample.codes,true).select(sample,setOf("T741"),false)
        assertTrue(selected.valid())
        assertEquals(setOf("T742"),selected.rules.last().values)
        assertEquals(EventOptions.factory,selected.select(sample,sample.codes,false).rules)
    }
}
