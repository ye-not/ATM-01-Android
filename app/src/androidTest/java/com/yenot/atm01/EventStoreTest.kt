package com.yenot.atm01

import androidx.test.platform.app.InstrumentationRegistry
import com.yenot.atm01.core.domain.datasource.DataSourceType
import com.yenot.atm01.core.domain.events.*
import com.yenot.atm01.core.model.AircraftPosition
import com.yenot.atm01.data.EventStore
import java.nio.file.Files
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class EventStoreTest {
    @Test fun unreadRevisionAndClear() {
        val dir = Files.createTempDirectory(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath(),"read").toFile()
        val owner = Journal(DataSourceType.REPLAY,"test")
        val row = Entry("episode",Topic.EMERGENCY,owner.mode,owner.session,owner.source,
            "track",Instant.EPOCH,Instant.EPOCH,"ACTIVE","7700")
        fun batch(rev: Int) = Delta(listOf(row.copy(revision=rev)),emptyList(),emptyList())
        EventStore(dir).use {
            it.save(owner,batch(0),1)
            assertEquals(1,it.unread()["REPLAY"])
            it.read(row.id,0)
            it.save(owner,batch(0),2)
            assertTrue(it.unread().isEmpty())
            it.save(owner,batch(1),3)
            assertEquals(1,it.unread()["REPLAY"])
            it.clear("REPLAY",Topic.EMERGENCY)
            it.save(owner,batch(1),4)
            assertEquals(0,it.list(0,null).first)
        }
        EventStore(dir).use { assertTrue(it.unread().isEmpty()) }
    }

    @Test fun persistenceRetentionAndRights() {
        val dir = Files.createTempDirectory(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath(),"journal").toFile()
        val day = Duration.ofDays(1)
        val owner = Journal(DataSourceType.SIMULATOR,"test")
        val row = Entry("episode",Topic.EMERGENCY,owner.mode,owner.session,owner.source,
            "track",Instant.EPOCH,Instant.EPOCH,"ACTIVE","7700")
        fun point(n: Int) = Fix("track",AircraftPosition(50.0,37.0,updatedAt = Instant.ofEpochSecond(n.toLong())),owner.source)
        val batch = Delta(listOf(row,row.copy(id="system",topic=Topic.SYSTEM,status="INFO")),listOf(point(0)),emptyList())
        try {
            EventStore(dir).use {
                it.save(Journal(DataSourceType.LIVE,"blocked"),batch,0)
                assertTrue(runCatching {
                    it.save(owner,batch.copy(fixes = listOf(point(1).copy(source = "mixed"))),0)
                }.isFailure)
                assertTrue(dir.list()!!.isEmpty())
                repeat(2) { _ -> it.save(owner,batch,0) }
                assertEquals(1,it.history(owner.session,"track",-1).size)
                assertEquals(2,it.list(0,null).first)
            }
            EventStore(dir).use {
                assertEquals("INTERRUPTED",it.list(0,Topic.EMERGENCY).second.single().status)
                it.prune(day.multipliedBy(7).toMillis(),day)
                assertTrue(it.history(owner.session,"track",-1).isEmpty())
                assertEquals(1,it.list(0,null).first)
                it.prune(day.multipliedBy(90).toMillis(),day)
                assertEquals(0,it.list(0,null).first)
            }
            EventStore(dir).use {
                it.save(owner,batch.copy(entries=List(250) { n -> row.copy(id="row$n") },fixes=List(720,::point)),0)
                assertEquals(50,it.list(0,null,offset=200).second.size)
                val page = it.history(owner.session,"track",-1)
                assertEquals(501,page.size)
                assertEquals(220,it.history(owner.session,"track",-1,page[499].time).size)
                assertEquals(61,it.history(owner.session,"track",-1,span=60000L).size)
                it.prune(day.multipliedBy(91).toMillis(),day)
                it.prune(day.multipliedBy(91).toMillis(),day)
            }
            EventStore(dir,65536).use {
                it.save(owner,batch.copy(fixes=List(2000,::point)),0)
                repeat(8) { _ -> it.prune(1,day) }
                assertTrue(it.bytes <= 65536)
                assertEquals(2,it.list(0,null).first)
            }
            EventStore(dir.resolve("events.db")).use {
                assertTrue(runCatching { it.save(owner,batch,0) }.isFailure)
            }
        } finally { dir.deleteRecursively() }
    }
}
