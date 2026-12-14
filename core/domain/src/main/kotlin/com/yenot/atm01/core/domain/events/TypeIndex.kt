package com.yenot.atm01.core.domain.events

/** Project-owned names. The family identifier stays stable when a variant is added. */
data class Family(val id: String, val maker: String, val model: String, val codes: Set<String>, val group: String) {
    fun matches(query: String) = listOf(maker,model,id,group).plus(codes).any { it.contains(query.trim(),true) }
}

val types = listOf(
    Family("il76","Ильюшин","Ил-76",setOf("ИЛ-76","IL-76"),Rule.groups.first()),
    Family("a320","Airbus","A320",setOf("A320"),"Passenger"),
    Family("b737","Boeing","737-800",setOf("B738"),"Passenger")
)

fun EventOptions.select(family: Family, codes: Set<String>, enable: Boolean): EventOptions {
    require(codes.all { it in family.codes })
    val changed = rules.mapNotNull { r ->
        if (r.topic != Topic.SPECIAL) r else (r.values - codes).takeIf { it.isNotEmpty() }?.let { r.copy(values = it) }
    }
    return copy(rules = if (!enable) changed else changed + Rule(MatchField.TYPE,codes,
        family.maker + " " + family.model,family.group))
}
