package app.barnwx

/**
 * One stored column of obs: its name there, its name in Ambient's records and its scale (stored whole number / scale = value).
 * Units: F, %, mph, degrees, hPa, in, W/m2, mi, ug/m3, ppm, cb; times are epoch seconds. The list is every reading in
 * github.com/ambient-weather/api-docs (docs/device-data.md) and must match FIELDS in tools/prep_db.py.
 * The [core] columns are always there. Any other is added to the table the first time the station reports it, so a station can have
 * any mix of sensors and pays nothing for the ones it lacks.
 */
class Field private constructor(val col: String, val ambient: String, val scale: Float, val ordinal: Int) {
    override fun toString() = col

    companion object {
        private val all = ArrayList<Field>()
        private fun f(col: String, ambient: String, scale: Float) = Field(col, ambient, scale, all.size).also { all += it }
        /** One per channel; # is the channel's number. */
        private fun each(col: String, ambient: String, scale: Float, channels: IntRange) = channels.map { f("$col$it", ambient.replace("#", "$it"), scale) }

        val TEMP = f("temp", "tempf", 10f); val DEW = f("dew", "dewPoint", 10f); val FEELS = f("feels", "feelsLike", 10f); val RH = f("rh", "humidity", 1f)
        val WIND = f("wind", "windspeedmph", 10f); val GUST = f("gust", "windgustmph", 10f); val DIR = f("dir", "winddir", 1f); val DIR10 = f("dir10", "winddir_avg10m", 1f)
        val PRES = f("pres", "baromrelin", 10f); val PABS = f("pabs", "baromabsin", 10f)          // stored as hPa
        val RRATE = f("rrate", "hourlyrainin", 100f); val RDAY = f("rday", "dailyrainin", 100f); val REVENT = f("revent", "eventrainin", 100f)
        val RWEEK = f("rweek", "weeklyrainin", 100f); val RMONTH = f("rmonth", "monthlyrainin", 100f); val RYEAR = f("ryear", "yearlyrainin", 100f)
        val SOLAR = f("solar", "solarradiation", 1f); val UV = f("uv", "uv", 1f)
        val LHOUR = f("lhour", "lightning_hour", 1f); val LDAY = f("lday", "lightning_day", 1f); val LDIST = f("ldist", "lightning_distance", 10f); val LTIME = f("ltime", "lightning_time", 1f)
        val TIN = f("tin", "tempinf", 10f); val RHIN = f("rhin", "humidityin", 1f); val DEWIN = f("dewin", "dewPointin", 10f); val FEELSIN = f("feelsin", "feelsLikein", 10f)
        private val T1 = f("t1", "temp1f", 10f); private val RH1 = f("rh1", "humidity1", 1f); private val DEW1 = f("dew1", "dewPoint1", 10f); private val FEELS1 = f("feels1", "feelsLike1", 10f)
        val PM25 = f("pm25", "pm25", 10f); val PM25D = f("pm25d", "pm25_24h", 10f); val AQI = f("aqi", "aqi_pm25", 1f)
        val PM25IN = f("pm25in", "pm25_in_aqin", 10f); val PM10IN = f("pm10in", "pm10_in_aqin", 10f); val CO2 = f("co2", "co2_in_aqin", 1f)
        val BOUT = f("bout", "battout", 1f); val BIN = f("bin", "battin", 1f); private val B1 = f("b1", "batt1", 1f)
        val B25 = f("b25", "batt_25", 1f); val BCO2 = f("bco2", "batt_co2", 1f); val BLIGHT = f("blight", "batt_lightning", 1f)
        val core: List<Field> = all.toList()

        // channels 1 to 10; index 0 is channel 1
        val T = listOf(T1) + each("t", "temp#f", 10f, 2..10); val RHS = listOf(RH1) + each("rh", "humidity#", 1f, 2..10)
        val DEWS = listOf(DEW1) + each("dew", "dewPoint#", 10f, 2..10); val FEELSS = listOf(FEELS1) + each("feels", "feelsLike#", 10f, 2..10)
        val B = listOf(B1) + each("b", "batt#", 1f, 2..10)
        val GDIR = f("gdir", "windgustdir", 1f); val GMAX = f("gmax", "maxdailygust", 10f)
        val WIND2 = f("wind2", "windspdmph_avg2m", 10f); val DIR2 = f("dir2", "winddir_avg2m", 1f); val WIND10 = f("wind10", "windspdmph_avg10m", 10f)
        val R24 = f("r24", "24hourrainin", 100f); val RTOTAL = f("rtotal", "totalrainin", 100f); val RLAST = f("rlast", "lastRain", 1f)
        val PM25I = f("pm25i", "pm25_in", 10f); val PM25ID = f("pm25id", "pm25_in_24h", 10f)              // the indoor PM2.5 monitor
        val PM25IND = f("pm25ind", "pm25_in_24h_aqin", 10f); val PM10IND = f("pm10ind", "pm10_in_24h_aqin", 10f)
        val AQID = f("aqid", "aqi_pm25_24h", 1f); val AQII = f("aqii", "aqi_pm25_in", 1f); val AQIID = f("aqiid", "aqi_pm25_in_24h", 1f)
        val AQIN = f("aqin", "aqi_pm25_aqin", 1f); val AQIND = f("aqind", "aqi_pm25_24h_aqin", 1f)
        val AQI10 = f("aqi10", "aqi_pm10_aqin", 1f); val AQI10D = f("aqi10d", "aqi_pm10_24h_aqin", 1f)
        val CO2X = f("co2x", "co2", 1f); val CO2IND = f("co2ind", "co2_in_24h_aqin", 1f)
        val TAIR = f("tair", "pm_in_temp_aqin", 10f); val RHAIR = f("rhair", "pm_in_humidity_aqin", 1f)
        val SOILT = each("st", "soiltemp#", 10f, 1..10); val SOILM = each("sm", "soilhum#", 1f, 1..10); val SOILC = each("sc", "soiltens#", 10f, 1..4)
        val LEAF = each("lw", "leafwetness#", 1f, 1..8)
        val GDD = f("gdd", "gdd", 10f); val ETOS = f("etos", "etos", 1000f); val ETRS = f("etrs", "etrs", 1000f)
        val LEAK = each("leak", "leak#", 1f, 1..4); val RELAY = each("relay", "relay#", 1f, 1..10)
        val B25IN = f("b25in", "batt_25in", 1f); val BSOIL = each("bsm", "battsm#", 1f, 1..4); val BCELL = f("bcell", "batt_cellgateway", 1f); val BLEAK = each("bleak", "batleak#", 1f, 1..4)

        /** Wet bulb globe temperature: heat, damp, wind and sun in one. Not in Ambient's list; the stations that measure it send it. */
        val WBGT = f("wbgt", "wbgtf", 10f)

        val entries: List<Field> = all.toList()

        /** Wind directions. */
        val TURNS = listOf(DIR, GDIR, DIR2, DIR10)
        /** An hour's value of these is its highest: peaks, counts and states, and the times of the last rain and strike. */
        val PEAKS = setOf(GUST, GMAX, RRATE, RDAY, REVENT, RWEEK, RMONTH, RYEAR, R24, RTOTAL, RLAST, LHOUR, LDAY, LTIME, GDD, BOUT, BIN, B25, B25IN, BCO2, BLIGHT, BCELL) + B + BSOIL + BLEAK + LEAK + RELAY

        /** Particle readings: 999 or more is a sensor error, and spoils the index worked out from it. */
        val PM = setOf(PM25, PM25D, PM25IN, PM10IN, PM25I, PM25ID, PM25IND, PM10IND)
        /** What is measured inside the house; it is shown apart from the weather. A numbered sensor or a CO2 meter can be anywhere: see Places. */
        val INDOOR = setOf(TIN, RHIN, DEWIN, FEELSIN, PM25IN, PM10IN, CO2, PM25I, PM25ID, PM25IND, PM10IND, AQII, AQIID, AQIN, AQIND, AQI10, AQI10D, CO2IND, TAIR, RHAIR)
        val INDEX = mapOf(AQI to PM25, AQID to PM25D, AQII to PM25I, AQIID to PM25ID, AQIN to PM25IN, AQIND to PM25IND, AQI10 to PM10IN, AQI10D to PM10IND)
    }
}
