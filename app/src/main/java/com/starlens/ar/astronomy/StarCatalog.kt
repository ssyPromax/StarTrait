package com.starlens.ar.astronomy

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * Full-Sky Official Hipparcos (5,044 stars down to Vmag 6.0) & 88 IAU Constellations Catalog.
 * Loaded from compact embedded TSV resources (`celestial/stars_v6.tsv` & `celestial/constellations_88.tsv`).
 */
object StarCatalog {

    private val richDescriptions: Map<String, String> = mapOf(
        "ORI" to "冬季夜空最耀眼的王者星座。中央参宿一、参宿二、参宿三连成“猎户腰带”，左上为红超巨星参宿四，右下为蓝白超巨星参宿七。",
        "UMA" to "北天最著名的星座，包含家喻户晓的“北斗七星”（天枢、天璇、天玑、天权、玉衡、开阳、瑶光），天璇至天枢延长约5倍直指北极星。",
        "UMI" to "勺柄末端即为北极星（勾陈一），紧邻北天极，千百年来为北半球观星者指引正北方向。",
        "CAS" to "北天极附近的标志性“W”形五颗亮星（王良一、王良四、策、阁道三、阁道二），与北斗七星隔北极星遥遥相对。",
        "PER" to "秋冬季银河中的英雄星座，主星天船三（α Per）周围环绕英仙座星协，大陵五（β Per）是著名的食变星原型。",
        "TAU" to "黄道十二宫之一，橙红巨星毕宿五构成牛眼，肩部闪耀着肉眼清晰可见的著名昴星团（七姊妹星团 M45）。",
        "AUR" to "显著的五边形星座，主星五车二（Capella，视星等 0.08）是全天第六亮星，泛着温暖的金黄色光芒。",
        "AND" to "自飞马大正方形东北角延伸出的长链星座，奎宿九与天大将军一引领观星者寻找著名的仙女座大星系（M31）。",
        "TRI" to "位于仙女座、英仙座与白羊座之间精致的狭长直角三角形小星座，主星为娄宿增六（β Tri），近旁有本星系群第三大星系 M33。",
        "ARI" to "黄道十二宫之首，娄宿三（Hamal）、娄宿一与娄宿二在飞马座与昴星团之间连成简洁醒目的折线。",
        "CMA" to "拥有全天除太阳外最明亮的恒星——天狼星（视星等 -1.44），与参宿四、南河三共同构成冬季大三角。",
        "GEM" to "两颗明亮主星北河二与北河三并肩闪耀，每年12月著名的双子座流星雨辐射点位于此天区。",
        "LEO" to "春季星空核心黄道星座，前端反问号形“狮子镰刀”勾勒出雄狮头部，底部主星为轩辕十四，尾部为五帝座一。",
        "VIR" to "全天面积第二大的黄道星座，蓝白色一等亮星角宿一（Spica）参与组成春季大三角。",
        "BOO" to "形似巨大风筝，主星大角星（Arcturus，视星等 -0.05）是北天夜空最明亮的恒星。",
        "LYR" to "夏季星空明珠，主星织女星（Vega，视星等 0.03）是夏季大三角最亮的顶点。",
        "CYG" to "沿夏季银河展翅高飞的“北十字”，尾部亮星天津四与织女星、牛郎星组成夏季大三角。",
        "AQL" to "主星河鼓二即“牛郎星”，两侧紧伴河鼓一与河鼓三（扁担星），与织女星隔银河相望。",
        "SCO" to "夏季南方低空壮丽的S形黄道星座，心脏位置闪耀着鲜红超巨星心宿二（大火）。",
        "SGR" to "银心所在方向，亮星连成独特的“茶壶”轮廓，包含中国传统星官“南斗六星”。",
        "PEG" to "秋季星空的寻星路标，与仙女座壁宿二共同围成广阔的“飞马大正方形”。",
        "CRU" to "南天标志性的精致十字星座，长轴延长约4.5倍直指南天极。"
    )

    val constellations: List<Constellation> by lazy {
        loadConstellations()
    }

    val constellationById: Map<String, Constellation> by lazy {
        constellations.associateBy { it.id }
    }

    /** Complete catalog of all 5,044 Hipparcos stars down to Vmag 6.0 (sorted brightest first). */
    val allStars: List<StarEntry> by lazy {
        loadAllStars()
    }

    /** Bright & medium stars (Vmag <= 4.75, ~1,250 stars) for smooth 60fps real-time AR sky rendering. */
    val arStars: List<StarEntry> by lazy {
        allStars.filter { it.magnitude <= 4.75f }
    }

    /** Legacy property alias pointing to AR bright/medium stars while keeping full catalog in [allStars]. */
    val stars: List<StarEntry>
        get() = arStars

    val starById: Map<String, StarEntry> by lazy {
        allStars.associateBy { it.id }
    }

    val starByHip: Map<Int, StarEntry> by lazy {
        allStars.associateBy { it.hipId }
    }

    val constellationCentroids: Map<String, Vec3> by lazy {
        constellations.associate { it.id to it.centerJ2000 }
    }

    /**
     * Estimates which of the 88 IAU constellations contains a given J2000 sky direction
     * via nearest Hipparcos catalog star membership (5,044 dense reference points across all 88 constellations!).
     */
    fun estimateConstellationAt(j2000Dir: Vec3): Constellation {
        val u = j2000Dir.normalized()
        var bestStar = allStars.first()
        var bestDot = -2.0
        for (s in allStars) {
            val d = u.dot(s.j2000Vec)
            if (d > bestDot) {
                bestDot = d
                bestStar = s
            }
        }
        return constellationById[bestStar.constellationId] ?: constellations.first()
    }

    private fun seasonFor(raHours: Double, decDeg: Double): String {
        if (decDeg >= 58.0) return "北天拱极星座"
        if (decDeg <= -52.0) return "南天深空星座"
        return when {
            raHours >= 21.5 || raHours < 3.5 -> "秋季星空"
            raHours < 9.5 -> "冬季星空"
            raHours < 15.5 -> "春季星空"
            else -> "夏季星空"
        }
    }

    private fun loadConstellations(): List<Constellation> {
        val stream = StarCatalog::class.java.classLoader
            ?.getResourceAsStream("celestial/constellations_88.tsv")
            ?: error("Missing celestial/constellations_88.tsv resource")

        val list = ArrayList<Constellation>(88)
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val parts = line.split('\t')
                if (parts.size < 6) continue
                val id = parts[0].trim()
                val nameZh = parts[1].trim()
                val nameLatin = parts[2].trim()
                val rank = parts[3].trim().toIntOrNull() ?: 2
                val cRa = parts[4].trim().toDoubleOrNull() ?: 0.0
                val cDec = parts[5].trim().toDoubleOrNull() ?: 0.0
                val segStr = if (parts.size >= 7) parts[6].trim() else ""

                val segs = if (segStr.isEmpty()) {
                    emptyList()
                } else {
                    segStr.split(';').mapNotNull { token ->
                        val nums = token.split(',')
                        if (nums.size == 4) {
                            doubleArrayOf(
                                nums[0].toDouble(),
                                nums[1].toDouble(),
                                nums[2].toDouble(),
                                nums[3].toDouble()
                            )
                        } else null
                    }
                }

                val season = seasonFor(cRa, cDec)
                val desc = richDescriptions[id]
                    ?: "国际天文学联合会（IAU）全天88星座之一（$nameLatin），主要观测季为$season，中心位于赤经 ${"%.1f".format(cRa)}h、赤纬 ${"%+.0f°".format(cDec)}。"

                list.add(
                    Constellation(
                        id = id,
                        nameZh = nameZh,
                        nameLatin = nameLatin,
                        rank = rank,
                        centerRaHours = cRa,
                        centerDecDeg = cDec,
                        season = season,
                        description = desc,
                        lineSegmentsRadec = segs
                    )
                )
            }
        }
        // Sort so rank 1 & 2 prominent constellations appear first in search lists
        return list.sortedWith(compareBy<Constellation> { it.rank }.thenBy { it.id })
    }

    private fun loadAllStars(): List<StarEntry> {
        val stream = StarCatalog::class.java.classLoader
            ?.getResourceAsStream("celestial/stars_v6.tsv")
            ?: error("Missing celestial/stars_v6.tsv resource")

        val list = ArrayList<StarEntry>(5100)
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val p = line.split('\t')
                if (p.size < 9) continue
                val hip = p[0].toIntOrNull() ?: continue
                val raHours = p[1].toDoubleOrNull() ?: continue
                val decDeg = p[2].toDoubleOrNull() ?: continue
                val mag = p[3].toFloatOrNull() ?: continue
                val bv = p[4].toFloatOrNull() ?: 0.1f
                val constId = p[5]
                val nameZh = p[6]
                val nameEn = p[7]
                val desig = p[8]

                list.add(
                    StarEntry(
                        id = "HIP_$hip",
                        hipId = hip,
                        nameZh = nameZh,
                        nameEn = nameEn.ifEmpty { desig },
                        bayer = desig,
                        constellationId = constId,
                        raHours = raHours,
                        decDeg = decDeg,
                        magnitude = mag,
                        bvColorIndex = bv
                    )
                )
            }
        }
        return list.sortedBy { it.magnitude }
    }
}
