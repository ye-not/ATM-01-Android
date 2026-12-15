package com.yenot.atm01.core.domain.events

/** Project-owned names. The family identifier stays stable when a variant is added. */
data class Family(val id: String, val maker: String, val model: String, val codes: Set<String>, val group: String) {
    fun matches(query: String) = listOf(maker,model,id,group).plus(codes).any { it.contains(query.trim(),true) }
}

/** Mictronics ODC-By. Each line is a unique designator, description and wake category. */
internal val designs by lazy {
    requireNotNull(Family::class.java.getResourceAsStream("/icao-types.tsv")).bufferedReader().useLines { rows ->
        rows.associate { line -> line.substringBefore('\t') to line.substringAfter('\t') }
    }
}

internal val specialFamilies = listOf(
    Family("il76","Ильюшин","Ил-76",setOf("ИЛ-76","IL-76","IL76"),"Heavy transport"),
    Family("an124","Антонов","Ан-124",setOf("A124"),"Heavy transport"),
    Family("c5","Lockheed","C-5 Super Galaxy",setOf("C5M"),"Heavy transport"),
    Family("c17","Boeing","C-17",setOf("C17"),"Heavy transport"),
    Family("beluga","Airbus","Beluga / XL",setOf("A3ST","A337"),"Special cargo"),
    Family("dreamlifter","Boeing","747 Dreamlifter",setOf("BLCF"),"Special cargo"),
    Family("b747","Boeing","747",setOf("B741","B742","B743","B744","B748","B74R","B74S"),"Rare passenger"),
    Family("a380","Airbus","A380",setOf("A388"),"Rare passenger"),
    Family("il96","Ильюшин","Ил-96",setOf("IL96"),"Rare passenger"),
    Family("dc3","Douglas","DC-3",setOf("DC3"),"Historic")
)

val types by lazy {
    val named = specialFamilies + listOf(
        Family("a320","Airbus","A320",setOf("A320"),"Passenger"),
        Family("b737","Boeing","737-800",setOf("B738"),"Passenger")
    )
    val assigned = named.flatMap { it.codes }.toSet()
    named + (designs.keys - assigned).map { Family(it,"",it,setOf(it),"Other") }
}

fun EventOptions.select(family: Family, codes: Set<String>, enable: Boolean): EventOptions {
    require(codes.all { it in family.codes })
    val changed = rules.mapNotNull { r ->
        if (r.topic != Topic.SPECIAL) r else (r.values - codes).takeIf { it.isNotEmpty() }?.let { r.copy(values = it) }
    }
    return copy(rules = if (!enable) changed else changed + Rule(MatchField.TYPE,codes,
        (family.maker + " " + family.model).trim(),family.group))
}
