package com.obdscanner

import com.obdscanner.car.CarDb
import com.obdscanner.car.SignalFormat
import com.obdscanner.obd.Make
import com.obdscanner.obd.ObdModules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class CarDbTest {
    companion object {
        /** The app's own assets (unit tests run in app/). */
        fun load(force: Boolean = false) {
            if (CarDb.families.isNotEmpty() && !force) return
            CarDb.load(texts())
        }

        fun texts(): List<String> {
            val dirs = listOf(File("data/cars"), File("data/cars/obdb"))
            return dirs.flatMap { d -> d.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }.map { it.readText() } }
        }

        @BeforeClass @JvmStatic
        fun setUp() = load()
    }

    /** 1.04 hung on startup: merging commands was quadratic. On a desktop JVM the whole database parses well under a second. */
    @Test
    fun loadsFast() {
        // Timed warm: the first parse in a test JVM also pays for class loading and the JIT, several times
        // more on a CI runner than here. Quadratic merging (1.04) took seconds even warm.
        val texts = texts()
        CarDb.load(texts)
        val t0 = System.currentTimeMillis()
        CarDb.load(texts)
        val ms = System.currentTimeMillis() - t0
        println("car database parsed in $ms ms (warm)")
        assertTrue("parse took $ms ms", ms < 1500)
    }

    @Test
    fun everyEntryLoads() {
        assertTrue("refused entries:\n" + CarDb.problems.joinToString("\n"), CarDb.problems.isEmpty())
        assertTrue(CarDb.models.isNotEmpty())
    }

    /** Whatever is in the files, the app only ever sends read requests to one module's physical id. */
    @Test
    fun onlyReadRequests() {
        val all = CarDb.families.values.flatMap { it.commands } + CarDb.dialects.values.flatMap { it.commands }
        for (c in all) {
            assertTrue(c.key, c.service == "21" || c.service == "22")
            assertTrue(c.key, c.req in 0x700..0x7FF && c.req != 0x7DF)
            assertTrue(c.key, c.resp in 0x700..0x7FF)
            assertTrue(c.key, if (c.service == "21") c.did in 0..0xFF else c.did in 0..0xFFFF)
        }
    }

    @Test
    fun refusesWritesAndBroadcast() {
        val saved = CarDb.families
        try {
            fun cmd(hdr: String, svc: String, did: String) =
                """{"hdr":"$hdr","svc":"$svc","did":"$did","signals":[{"id":"x","name":{"en":"x"},"fmt":{"len":8}}]}"""
            CarDb.load(listOf("""{"family":"t","brands":[],"commands":[${listOf(
                cmd("7E0", "2E", "F190"), // WriteDataByIdentifier
                cmd("7E0", "31", "0101"), // RoutineControl
                cmd("7E0", "10", "03"), // session
                cmd("7DF", "22", "F190"), // broadcast
                cmd("18DA10F1", "22", "F190"), // 29-bit
                cmd("7E0", "22", "F1"), // wrong DID length
                cmd("7E0", "22", "F190"), // the only good one
            ).joinToString(",")}]}"""))
            assertEquals(listOf("7E0:22.F190"), CarDb.family("t")!!.commands.map { it.key })
            assertEquals(6, CarDb.problems.size)
        } finally {
            CarDb.load(emptyList())
            load()
            assertTrue(saved.keys == CarDb.families.keys)
        }
    }

    @Test
    fun makeFromVin() {
        assertEquals(Make.GM, Make.fromVin("1G6DM577980123456"))
        assertEquals(Make.GM, Make.fromVin("W0L0AHL3575000000"))
        assertEquals(Make.VAG, Make.fromVin("XW8ZZZ61ZBG000000"))
        assertEquals(Make.VAG, Make.fromVin("wvwzzz6rzcy000000"))
        assertEquals(Make.TOYOTA, Make.fromVin("JTMZD33V300012345"))
        assertEquals(Make.LADA, Make.fromVin("XTAGFK330GY000000"))
        assertEquals(Make.HYUNDAI, Make.fromVin("Z94CT41DBBR000000"))
        assertEquals(Make.OTHER, Make.fromVin("SALLAAA1000000000"))
        assertEquals(Make.OTHER, Make.fromVin(null))
        assertEquals(Make.OTHER, Make.fromVin(""))
        assertEquals("Cadillac", CarDb.brandOf("1G6DM577980123456")?.name)
        // Hyundai Coupe 2003: the ECU keeps its VIN with 'x' placeholders.
        val coupe = CarDb.detect("KMHHxxxDx3Uxxxxxx")
        assertEquals("Coupe / Tiburon", coupe?.model)
        assertEquals(2003..2003, coupe?.years)
        // Leaf by generation (US/UK VINs; a JDM one has none and is recognised by the battery module's answer), Outlander PHEV by its model code.
        assertEquals("ZE0 / AZE0", CarDb.detect("JN1AZ0CP8BT000000")?.gen)
        assertEquals("ZE1", CarDb.detect("1N4AZ1CP0KC000000")?.gen)
        assertEquals("leaf_ze1", CarDb.detect("SJNFAAZE1U0000000")?.knownBlocks?.get(0x79B)?.dialect)
        assertEquals("Outlander PHEV", CarDb.detect("JMBXDGG2WGZ000000")?.model)
        // A petrol Outlander III (GF2W) isn't the PHEV; the GF has no VIN pattern of its own yet.
        assertTrue(CarDb.detect("JMBXTGF2WFZ000000")?.model != "Outlander PHEV")
        // Mazda CX-5 KE by its model code: a European VIN (no model year) connected with the app, a US one decoded by stat.vin.
        assertEquals("KE", CarDb.detect("JMZKE897800247874")?.takeIf { it.model == "CX-5" }?.gen)
        assertEquals("KE", CarDb.detect("JM3KE2CE3D0123804")?.takeIf { it.model == "CX-5" }?.gen)
        // A European KF may still say KE: the CX-5 of issue #3 is a 2018 KF (its owner; its modules' serials) with JMZKE…;
        // the 7th character tells them apart (W on every European KF seen, 9 on the KE). The US KF says KF.
        assertEquals("KF", CarDb.detect("JMZKEEW7A00703498")?.takeIf { it.model == "CX-5" }?.gen)
        assertEquals("KF", CarDb.detect("JMZKFGW1A90272013")?.takeIf { it.model == "CX-5" }?.gen)
        assertEquals("KF", CarDb.detect("JMZKF6WEA90360718")?.takeIf { it.model == "CX-5" }?.gen)
        assertEquals("KF", CarDb.detect("JM3KFBCM3J0427327")?.takeIf { it.model == "CX-5" }?.gen)
        // Pontiac Vibe: a Toyota Matrix built by NUMMI under its own WMI, the generation by the model year.
        assertEquals(Make.TOYOTA, Make.fromVin("5Y2SP678X9Z410428"))
        assertEquals("Pontiac", CarDb.brandOf("5Y2SP678X9Z410428")?.name)
        assertEquals("E140", CarDb.detect("5Y2SP678X9Z410428")?.gen)
        assertEquals("E130", CarDb.detect("5Y2SL62875Z000000")?.gen)
        // Lada Vesta: the developer's phone on a 2022 Vesta (2026-10-31), XTAGFK by its VIN — it came out «model unknown».
        assertEquals("Vesta", CarDb.detect("XTAGFK330NY614599")?.model)
        // Subaru Outback BT (NHTSA vPIC): the 6th character G — the 2.4 turbo, whose engine reads codes as "uds2" and
        // keeps the family's parameters; A — the 2.5, the family's default dialect.
        val xt = CarDb.detect("4S4BTGND8M3164262")
        assertEquals("Outback BT", xt?.let { "${it.model} ${it.gen}" })
        assertEquals(listOf("FA24 (turbo)"), xt?.engines?.map { it.code })
        val d = CarDb.dialect(xt?.knownBlocks?.get(0x7E0)?.dialect)
        assertEquals("uds2", d?.dtcFormat)
        assertTrue(d?.familyCommands == true)
        // «Скан блоков» starts on where Subaru's known parameters are; the generic list follows.
        val ranges = com.obdscanner.gm.ScanRanges.forMake(false, CarDb.family("subaru"))
        assertEquals(0x1000..0x13FF, ranges.first().second)
        assertTrue(ranges.toString(), ranges.any { it.second == 0x3000..0x30FF })
        assertEquals(com.obdscanner.gm.ScanRanges.other, ranges.takeLast(com.obdscanner.gm.ScanRanges.other.size))
        assertEquals(com.obdscanner.gm.ScanRanges.gm, com.obdscanner.gm.ScanRanges.forMake(true, CarDb.family("gm")))
        // Its CVT answers OBDb's TCM set at 7E1 (OBDb asks 7A3); the wheels at 7B0 carry the roles «Безопасность+» asks.
        val cmds = CarDb.family("subaru")!!.commandsFor(xt)
        val temp = cmds.single { it.req == 0x7E1 && it.did == 0x10D2 }.signals.single()
        assertEquals("cvt_temp", temp.role)
        assertEquals(69.0, temp.fmt.decode(intArrayOf(0x77))!!.first!!, 1e-9)
        assertEquals(2.42, cmds.single { it.req == 0x7E1 && it.did == 0x113E }.signals.single().fmt.decode(intArrayOf(0x02, 0x6C))!!.first!!, 0.005)
        val wheels = cmds.filter { it.req == 0x7B0 && it.did in 0x1024..0x1027 }
        assertEquals(listOf("wheel_fr", "wheel_fl", "wheel_rr", "wheel_rl"), wheels.sortedBy { it.did }.map { it.signals.single().role })
        assertEquals(150.9, wheels.first().signals.single().fmt.decode(intArrayOf(0x0A, 0x7A))!!.first!!, 0.05)
        // The FA24's 10E7 answers 00 whatever the oil: no value, not −40 °C.
        val oil = cmds.single { it.req == 0x7E0 && it.did == 0x10E7 }.signals.single()
        assertNull(oil.fmt.decode(intArrayOf(0x00))?.first)
        assertEquals(88.0, oil.fmt.decode(intArrayOf(0x80))!!.first!!, 1e-9)
        val na = CarDb.detect("4S4BTAFCXM3118676")
        assertEquals(listOf("FB25"), na?.engines?.map { it.code })
        assertNull(na?.knownBlocks?.get(0x7E0))
        // Book D of GM's standard is shared by the CTS, CT5 and CT4: the model year tells a 2021 CT5 from a 2008 CTS,
        // the 5th character a CT4 from a CT5, the 8th narrows the engine (owner's 2021 CT5: T = Premium Luxury AWD, W = LGY).
        val ct5 = CarDb.detect("1G6DT5RWXM0113735")
        assertEquals("CT5", ct5?.model)
        assertEquals(listOf("LGY"), ct5?.engines?.map { it.code })
        assertEquals("2nd gen", CarDb.detect("1G6DM577980123456")?.gen)
        assertEquals("CT4", CarDb.detect("1G6DA5RL0S0000000")?.model)
    }

    @Test
    fun modelYear() {
        assertEquals(2008, CarDb.modelYear("1G6DM577980123456"))
        assertEquals(2011, CarDb.modelYear("XW8ZZZ61ZBG000000"))
        assertEquals(2016, CarDb.modelYear("XTAGFK330GY000000"))
        assertNull(CarDb.modelYear("123"))
        // European Fords keep the year in the 11th character: the Focus II of 2010 (10th = H would say 2017) and of 2009.
        assertEquals(2010, CarDb.modelYear("X9FHXXEEDHAB14494"))
        assertEquals(2009, CarDb.modelYear("X9FGXXEEDG9M23538"))
        assertNull(CarDb.modelYear("X9FHXXEEDH"))
        // Mazda's export VINs have no year: a 2023 CX-5 KF has «9» in the 10th place, not 2009. The US ones do.
        assertNull(CarDb.modelYear("JMZKF6WEA90360718"))
        assertNull(CarDb.modelYear("JMZKEEW7A00703498"))
        assertEquals(2018, CarDb.modelYear("JM3KFBCM3J0427327"))
    }

    /** OBDb values merged into a curated request: not on its bits, and not with a main-screen role it already has. */
    @Test
    fun obdbMergeKeepsCuratedValues() {
        fun sig(id: String, bix: Int, len: Int, add: Double, role: String?, curated: Boolean, le: Boolean = false) =
            com.obdscanner.car.ExtSignal(id, id, "°C", 0, "?", "main", role, SignalFormat(bix, len, 1.0, 1.0, add, false, null, le), curated = curated)
        fun cmd(vararg s: com.obdscanner.car.ExtSignal, source: String) =
            com.obdscanner.car.ExtCommand(0x7E1, 0x7E9, "22", 0x2104, 1000, s.toList(), source = source)
        val f = com.obdscanner.car.CarFamily("t", "t")
        f.addCommand(cmd(sig("DSG_OIL", 0, 16, 0.0, "atf_temp", true, le = true), source = "db"))
        f.addCommand(cmd(
            sig("SQ7_ATF", 0, 8, -40.0, "atf_temp", false),      // the same bytes, another scaling: left out
            sig("OTHER_ATF", 24, 8, -40.0, "atf_temp", false),   // other bytes: kept, but the card stays the curated value's
            sig("SLIP", 32, 16, 0.0, "tc_slip", false),          // a new role: kept with it
            source = "obdb"))
        val got = f.commands.single().signals
        assertEquals(listOf("DSG_OIL", "OTHER_ATF", "SLIP"), got.map { it.id })
        assertEquals(listOf("atf_temp", null, "tc_slip"), got.map { it.role })
    }

    @Test
    fun signalBits() {
        val d = intArrayOf(0x12, 0x34, 0xF0)
        assertEquals(0x12L, SignalFormat(0, 8, 1.0, 1.0, 0.0, false, null).raw(d))
        assertEquals(0x1234L, SignalFormat(0, 16, 1.0, 1.0, 0.0, false, null).raw(d))
        assertEquals(0x3L, SignalFormat(10, 2, 1.0, 1.0, 0.0, false, null).raw(d)) // 0x34 = 0011 0100: bits 10-11
        assertEquals(-16L, SignalFormat(16, 8, 1.0, 1.0, 0.0, true, null).raw(d))
        assertNull(SignalFormat(16, 16, 1.0, 1.0, 0.0, false, null).raw(d))
        assertEquals(50.0, SignalFormat(0, 8, 1.0, 1.0, -40.0, false, null).decode(intArrayOf(90))!!.first!!, 1e-9)
        assertEquals(0.5, SignalFormat(0, 8, 1.0, 2.0, 0.0, false, null).decode(intArrayOf(1))!!.first!!, 1e-9)
        // VAG DSG 7E1 22 2104 → "7E9 62 21 04 34 00" = 52 °C, little-endian.
        assertEquals(52L, SignalFormat(0, 16, 1.0, 1.0, 0.0, true, null, le = true).raw(intArrayOf(0x34, 0x00)))
        assertEquals(-2L, SignalFormat(0, 16, 1.0, 1.0, 0.0, true, null, le = true).raw(intArrayOf(0xFE, 0xFF)))
        // A module's filler (Mazda CX-5 KE TPMS without wheel sensors: FF) is no value, not 350 kPa.
        val tp = SignalFormat(0, 8, 1373.0, 1000.0, 0.0, false, null, na = setOf(255L))
        assertEquals(null to tr("нет данных", "no data"), tp.decode(intArrayOf(0xFF)))
        assertEquals(240.3, tp.decode(intArrayOf(175))!!.first!!, 0.05)
    }

    /** A diesel-only DID (VAG 114F: soot on EDC17, misfires on a petrol ECU) is never sent to a car not known to be diesel. */
    @Test
    fun dieselOnlyNeedsDiesel() {
        val vag = CarDb.family("vag")!!
        val golf = CarDb.models.first { it.family == "vag" && it.model == "Golf" }
        assertTrue(vag.probeOrder(golf, null).none { "diesel" in it.fuel })
        assertTrue(vag.probeOrder(golf, "petrol").none { "diesel" in it.fuel })
        assertTrue(vag.probeOrder(golf, "diesel").any { "diesel" in it.fuel })
        // Known on another model only → probed last and always "(?)".
        val polo = CarDb.models.first { it.family == "vag" && it.model.startsWith("Polo") }
        val order = vag.probeOrder(polo, "petrol")
        val foreign = order.filter { c -> c.models.isNotEmpty() && c.models.none { it.equals(polo.model, true) } }
        assertTrue(foreign.all { c -> c.signals.all { it.confidence == "?" } })
    }

    /** CTS 2.8 (session 2026-09-30): the V8-only 22 119D answered a constant 248 "kPa" on the V6. */
    @Test
    fun cylinderFilter() {
        val gm = CarDb.family("gm")!!.commands
        fun keys(cyl: Int?) = gm.mapNotNull { it.forCylinders(cyl) }.map { it.key }.toSet()
        val v6 = keys(6)
        assertTrue("7E0:22.119D" !in v6) // barometric pressure, V8
        assertTrue("7E0:22.1251" in v6) // barometric pressure, V6
        assertTrue("7E0:22.11EC" !in v6 && "7E0:22.11ED" !in v6) // misfires, cylinders 7/8
        assertTrue("7E0:22.11EA" in v6 && "7E0:22.11EB" in v6) // misfires, cylinders 5/6
        val i4 = keys(4)
        assertTrue("7E0:22.11EA" !in i4 && "7E0:22.1206" in i4 && "7E0:22.1208" in i4)
        assertTrue("7E0:22.1251" !in keys(8) && "7E0:22.119D" in keys(8))
        assertEquals(gm.map { it.key }.toSet(), keys(null))
        // One answer carrying three sets of cylinders 1–6 (Hyundai 7E0 21 08): a four-cylinder drops 5–6 of each.
        val hy = CarDb.family("hyundai")!!.commands.first { it.key == "7E0:21.08" }
        val kept = hy.forCylinders(4)!!.signals
        assertEquals(hy.signals.size - 6, kept.size)
        assertTrue(kept.all { it.cyl == null || 4 in it.cyl!! })
    }

    /** Every value named after a cylinder (3 and up) or an engine layout carries `cyl`, curated or imported. */
    @Test
    fun cylinderNamesHaveCyl() {
        val perCyl = Regex("""\bcyl(?:inder)?\.?\s*#?\s*(\d+)\b""", RegexOption.IGNORE_CASE)
        val layout = Regex("""(?:^|[\s,(])V(6|8|10|12)(?:$|[\s,)])""")
        val missing = mutableListOf<String>()
        for (d in listOf(File("data/cars"), File("data/cars/obdb"))) {
            for (f in d.listFiles { x -> x.name.endsWith(".json") }.orEmpty()) {
                val cmds = org.json.JSONObject(f.readText()).optJSONArray("commands") ?: continue
                for (i in 0 until cmds.length()) {
                    val sigs = cmds.getJSONObject(i).getJSONArray("signals")
                    for (k in 0 until sigs.length()) {
                        val s = sigs.getJSONObject(k)
                        val en = s.getJSONObject("name").optString("en")
                        val n = perCyl.find(en)?.groupValues?.get(1)?.toInt()
                        if ((n != null && n >= 3 || layout.containsMatchIn(en)) && !s.has("cyl")) missing += "${f.name}: $en"
                    }
                }
            }
        }
        assertTrue("no cyl:\n" + missing.joinToString("\n"), missing.isEmpty())
    }

    /** The picker lists models by id: a repeated one crashed it (BMW E90, RAV4 XA20 split by years). */
    @Test
    fun modelIdsUnique() {
        val dup = CarDb.models.groupBy { it.id }.filter { it.value.size > 1 }.keys
        assertTrue("duplicate model ids: $dup", dup.isEmpty())
    }

    /** Nissan Sentra B11–B19: selectable models; OBDb/Nissan-Sentra requests cover B16–B18. */
    @Test
    fun nissanSentraModels() {
        val sentra = CarDb.models.filter { it.family == "nissan" && it.model == "Sentra" }
        assertEquals(listOf("B11", "B12", "B13", "B14", "B15", "B16", "B17", "B18", "B19"), sentra.map { it.gen })
        assertEquals(1982..1986, sentra.first().years)
        assertEquals(1987..1990, sentra[1].years)
        val b14 = sentra.single { it.gen == "B14" }
        assertEquals(1995..1999, b14.years)
        assertEquals(listOf("KA24", "GA16", "SR20"), b14.engines.map { it.code })
        assertEquals("B14", CarDb.detect("1N4AB41D9TC000000")?.gen)
        assertEquals("B16", CarDb.detect("3N1AB6AP3AL000000")?.gen)
        assertEquals("Sentra Classic", CarDb.detect("3N1PB21A5N4000000")?.model)
        assertEquals("Sentra Classic", CarDb.detect("3N1DB32A1S4000000")?.model)
        // vPIC-listed Sentra VIN patterns for the other generations.
        val vpic = mapOf(
            "JN1CB11B0D4000000" to "B11",
            "JN1PB2118J4000000" to "B12",
            "JN1EB31A4N4000000" to "B13",
            "1N4AB41A9T4000000" to "B14",
            "3N1AB51A42C000000" to "B15",
            "3N1AB6AE5AC000000" to "B16",
            "3N1AB7AE2F9000000" to "B17",
            "3N1AB8BV1PL000000" to "B18",
            "3N1AB9BV1TL000000" to "B19",
        )
        for ((vin, gen) in vpic) assertEquals("$vin -> $gen", gen, CarDb.detect(vin)?.gen)
        assertEquals("left_door", b14.obd)
        val nissan = CarDb.family("nissan")!!
        val b16 = nissan.commandsFor(sentra.single { it.gen == "B16" })
        assertTrue(b16.any { it.req == 0x7E0 && it.did == 0x1186 })
        assertTrue(b16.all { it.models.isEmpty() || "Sentra" in it.models })
        val b18 = nissan.commandsFor(sentra.single { it.gen == "B18" })
        assertTrue(b18.any { it.req == 0x743 && it.did == 0x0E01 })
        assertTrue(CarDb.models.none { it.family == "nissan" && it.model == "Tsuru" })
        val classic = CarDb.models.filter { it.family == "nissan" && it.model == "Sentra Classic" }
        assertEquals(listOf("B13"), classic.map { it.gen })
        assertEquals(1992..2017, classic.single().years)
        assertEquals(listOf(1.6, 2.0), classic.single().engines.map { it.liters })
    }

    /** Renault-platform modules answer on +0x20 (743 → 763); an OBDb command without a reply id must follow that. */
    @Test
    fun renaultReplyOffset() {
        val cands = com.obdscanner.obd.ObdModules.addressing(CarDb.family("renault"), "Renault").candidates
        assertTrue(0x743 to 0x763 in cands)
        assertTrue(0x7E0 to 0x7E8 in cands)
        val renault = CarDb.family("renault")!!.commands.filter { it.req !in 0x7E0..0x7E7 }
        assertTrue(renault.isNotEmpty() && renault.all { it.resp == it.req + 0x20 })
        assertEquals("MG", CarDb.brandOf("LSJA24U90XX000000")?.name)
    }

    /** A pick is saved as an id: a make alone or a model, and comes back the same. */
    @Test
    fun pickRoundTrip() {
        val make = CarDb.choice("brand:Toyota")
        assertEquals("toyota", make?.family)
        assertNull(make?.model)
        assertEquals("brand:Toyota", make?.id)
        val rav4 = CarDb.models.first { it.model == "RAV4" }
        assertEquals(rav4, CarDb.choice(rav4.id)?.model)
        assertNull(CarDb.choice("brand:NoSuchMake"))
        assertTrue(CarDb.brandNames.containsAll(listOf("Cadillac", "Lada", "Haval")))
    }

    /** The demo car: the VIN finds the CTS, which the database knows by its protocol and socket. */
    @Test
    fun ctsByVin() {
        val car = CarDb.detect("1G6DM577980123456")
        assertNotNull(car)
        assertEquals("CTS", car!!.model)
        assertEquals(6, car.protocol)
    }

    /**
     * The VSS-F's gearbox by the VIN (issue #5: AWD — 9T45, FWD — VT40 CVT): NHTSA vPIC decodes the US Trailblazer's
     * 5th character N R S U as AWD «Automatic 9», L M P T V as FWD CVT (2021–2022; the drive the same through 2026),
     * the Encore GX's C E G as AWD, B D F as FWD. A Korean VIN isn't decoded there: both gearboxes stay.
     */
    @Test
    fun gearboxesByVin() {
        assertEquals(listOf("9T45"), CarDb.detect("KL79MRSL8NB123456")!!.gearboxes.map { it.code })
        assertEquals(listOf("VT40"), CarDb.detect("KL79MPS28NB123456")!!.gearboxes.map { it.code })
        assertEquals(listOf("9T45"), CarDb.detect("KL4MMESL8MB123456")!!.gearboxes.map { it.code })
        assertEquals(listOf("9T45", "VT40"), CarDb.detect("KLAPD56LDMB029075")!!.gearboxes.map { it.code })
        CarDb.detect("KL79MRSL8NB123456")!!.gearboxes.single().let {
            assertEquals(9, it.ratios.size)
            assertEquals(1.446, it.ratios[5], 0.0)
        }
        assertTrue(CarDb.detect("KL79MPS28NB123456")!!.gearboxes.single().cvt)
        // GM's layouts: every model says how its engine sits; the CTS has the 6L50 our car's log shows.
        assertTrue(CarDb.families.getValue("gm").models.all { it.layout != null })
        val cts = CarDb.models.single { it.model == "CTS" && it.gen == "2nd gen" }
        assertEquals("longitudinal", cts.layout)
        assertEquals(listOf(4.065, 2.371, 1.551, 1.157, 0.853, 0.674), cts.gearboxes.single().ratios)
        assertEquals("transverse", CarDb.detect("KLAPD56LDMB029075")!!.layout)
    }

    /**
     * GM Korea's KLA is Daewoo in the WMI table, yet a model's own VIN pattern finds the Chevrolet built under it
     * (issue #1); the model's module names go over the family's, and only on that model.
     */
    @Test
    fun trailblazerByKoreanVin() {
        val car = CarDb.detect("KLAPD56LDMB029075")
        assertNotNull(car)
        assertEquals("Chevrolet", car!!.brand)
        assertEquals("Trailblazer", car.model)
        val gm = CarDb.families.getValue("gm")
        // The engine by the VIN where a source gives its code (8th character L = L3T in the owner's decode); the
        // model keeps all its engines, a VIN without a known code gets them all.
        assertEquals(listOf("L3T"), car.engines.map { it.code })
        assertTrue(CarDb.models.single { it.model == "Trailblazer" }.engines.size > 1)
        assertTrue(CarDb.detect("KL79MRSX8NB123456")!!.engines.size > 1)
        // US/Canada, model years 2020–2026 (L…T), by GM's VIN standard (MY25–26; the same codes since 2020 per the
        // owner and parts catalogues): L3T, LIH, LBP; the Encore GX the same way. A year past the standards isn't assumed.
        assertEquals(listOf("L3T"), CarDb.detect("KL79MRSL8NB123456")!!.engines.map { it.code })
        assertEquals(listOf("LIH"), CarDb.detect("KL4MMDS28LB123456")!!.engines.map { it.code })
        assertTrue(CarDb.detect("KL79MLSL3VB123456")!!.engines.size > 1)
        // GM's standards beyond the VSS-F: the XT5 of 2025 only (earlier years' coding isn't in them), and the Enclave
        // of 2025–2026 — a new generation, while the C1XX's VINs start the same.
        assertEquals(listOf("LGX"), CarDb.detect("1GYKNDRS5SZ123456")!!.engines.map { it.code })
        assertEquals(listOf("LSY"), CarDb.detect("1GYFNAR45SZ123456")!!.engines.map { it.code })
        assertNull(CarDb.detect("1GYKNCRS5KZ123456"))
        CarDb.detect("5GAEVBKS2TJ123456")!!.let { assertEquals("3rd gen", it.gen); assertEquals(listOf("LK0"), it.engines.map { e -> e.code }) }
        assertNull(CarDb.detect("5GAEVAKW5JJ123456"))
        assertEquals(listOf("L3T"), CarDb.detect("KL79MLSL3SB123456")!!.engines.map { it.code })
        assertEquals(listOf("LIH"), CarDb.detect("KL79MMS23TB123456")!!.engines.map { it.code })
        assertEquals(listOf("LBP"), CarDb.detect("KL4AMBSPXTB123456")!!.engines.map { it.code })
        // Modules by their own diagnostic address: the model's, then the family's — another trim may keep another
        // module at a CAN id (a front-wheel drive one has no rear drive at 24F), so the model names none by the id.
        val d = ObdModules.addressing(gm, "GM", names = car.names, diagNames = car.diagNames)
        assertTrue(d.diagName(0x62)!!.startsWith(tr("Проекция", "Head-up")))
        assertTrue(d.diagName(0x1B)!!.startsWith(tr("Задний привод", "Rear drive")))
        assertTrue(d.diagName(0x80)!!.startsWith(tr("Радио", "Radio")))
        // A BOSE car's amplifier (issue #1, 2026-10-22: 254 → 654, address 81, part number 42712504).
        assertTrue(d.diagName(0x81)!!.startsWith(tr("Усилитель звука", "Audio amplifier")))
        assertEquals(gm.modules!!.diagNames[0x40], d.diagName(0x40))
        assertEquals("24F", d.name(0x24F))
        assertNull(ObdModules.addressing(gm, "GM").diagName(0x62))
    }
}
