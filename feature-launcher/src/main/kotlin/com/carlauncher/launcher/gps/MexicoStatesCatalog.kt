package com.carlauncher.launcher.gps

import com.carlauncher.contracts.navigation.MexicoCityPoint
import com.carlauncher.contracts.navigation.MexicoStateRegion
import java.text.Normalizer
import java.util.Locale

/**
 * Catálogo geográfico 100% offline de las 32 Entidades Federativas de México
 * con límites (bounding boxes), capitales y ciudades principales para descarga
 * regional selectiva y búsqueda sin internet.
 */
object MexicoStatesCatalog {

    val ALL_32_STATES: List<MexicoStateRegion> = listOf(
        MexicoStateRegion(
            id = "MX-AGU", name = "Aguascalientes", capital = "Aguascalientes",
            north = 22.46, south = 21.62, east = -101.83, west = -102.88,
            centerLat = 21.8853, centerLon = -102.2916, estimatedSizeMb = 32,
            majorCities = listOf(
                MexicoCityPoint("Aguascalientes", 21.8853, -102.2916),
                MexicoCityPoint("Jesús María", 21.9614, -102.3436),
                MexicoCityPoint("Calvillo", 21.8469, -102.7186)
            )
        ),
        MexicoStateRegion(
            id = "MX-BCN", name = "Baja California", capital = "Mexicali",
            north = 32.72, south = 28.00, east = -112.65, west = -117.13,
            centerLat = 32.5149, centerLon = -117.0382, estimatedSizeMb = 95,
            majorCities = listOf(
                MexicoCityPoint("Tijuana", 32.5149, -117.0382),
                MexicoCityPoint("Mexicali", 32.6245, -115.4523),
                MexicoCityPoint("Ensenada", 31.8667, -116.5964),
                MexicoCityPoint("Rosarito", 32.3661, -117.0618),
                MexicoCityPoint("Tecate", 32.5722, -116.6253)
            )
        ),
        MexicoStateRegion(
            id = "MX-BCS", name = "Baja California Sur", capital = "La Paz",
            north = 28.00, south = 22.87, east = -109.40, west = -115.08,
            centerLat = 24.1426, centerLon = -110.3128, estimatedSizeMb = 78,
            majorCities = listOf(
                MexicoCityPoint("La Paz", 24.1426, -110.3128),
                MexicoCityPoint("Cabo San Lucas", 22.8905, -109.9167),
                MexicoCityPoint("San José del Cabo", 23.0614, -109.7026),
                MexicoCityPoint("Loreto", 26.0118, -111.3489)
            )
        ),
        MexicoStateRegion(
            id = "MX-CAM", name = "Campeche", capital = "San Francisco de Campeche",
            north = 20.85, south = 17.81, east = -89.12, west = -92.47,
            centerLat = 19.8301, centerLon = -90.5349, estimatedSizeMb = 64,
            majorCities = listOf(
                MexicoCityPoint("Campeche", 19.8301, -90.5349),
                MexicoCityPoint("Ciudad del Carmen", 18.6514, -91.8256),
                MexicoCityPoint("Champotón", 19.3558, -90.7236)
            )
        ),
        MexicoStateRegion(
            id = "MX-CHP", name = "Chiapas", capital = "Tuxtla Gutiérrez",
            north = 17.99, south = 14.53, east = -90.37, west = -94.14,
            centerLat = 16.7516, centerLon = -93.1030, estimatedSizeMb = 92,
            majorCities = listOf(
                MexicoCityPoint("Tuxtla Gutiérrez", 16.7516, -93.1030),
                MexicoCityPoint("San Cristóbal de las Casas", 16.7370, -92.6376),
                MexicoCityPoint("Tapachula", 14.9043, -92.2609),
                MexicoCityPoint("Comitán", 16.2511, -92.1342),
                MexicoCityPoint("Palenque", 17.5092, -91.9825)
            )
        ),
        MexicoStateRegion(
            id = "MX-CHH", name = "Chihuahua", capital = "Chihuahua",
            north = 31.78, south = 25.56, east = -103.30, west = -109.08,
            centerLat = 28.6330, centerLon = -106.0691, estimatedSizeMb = 128,
            majorCities = listOf(
                MexicoCityPoint("Chihuahua", 28.6330, -106.0691),
                MexicoCityPoint("Ciudad Juárez", 31.6904, -106.4245),
                MexicoCityPoint("Delicias", 28.1901, -105.4701),
                MexicoCityPoint("Cuauhtémoc", 28.4069, -106.8664),
                MexicoCityPoint("Hidalgo del Parral", 26.9317, -105.6664)
            )
        ),
        MexicoStateRegion(
            id = "MX-CMX", name = "Ciudad de México (CDMX)", capital = "Ciudad de México",
            north = 19.60, south = 19.05, east = -98.94, west = -99.37,
            centerLat = 19.4326, centerLon = -99.1332, estimatedSizeMb = 58,
            majorCities = listOf(
                MexicoCityPoint("Centro Histórico CDMX", 19.4326, -99.1332),
                MexicoCityPoint("Coyoacán", 19.3467, -99.1617),
                MexicoCityPoint("Polanco / Miguel Hidalgo", 19.4338, -99.1947),
                MexicoCityPoint("Santa Fe", 19.3605, -99.2736),
                MexicoCityPoint("Aeropuerto AICM", 19.4361, -99.0719)
            )
        ),
        MexicoStateRegion(
            id = "MX-COA", name = "Coahuila", capital = "Saltillo",
            north = 29.88, south = 24.54, east = -99.84, west = -103.96,
            centerLat = 25.4232, centerLon = -101.0053, estimatedSizeMb = 104,
            majorCities = listOf(
                MexicoCityPoint("Saltillo", 25.4232, -101.0053),
                MexicoCityPoint("Torreón", 25.5428, -103.4068),
                MexicoCityPoint("Monclova", 26.9077, -101.4205),
                MexicoCityPoint("Piedras Negras", 28.7000, -100.5231)
            )
        ),
        MexicoStateRegion(
            id = "MX-COL", name = "Colima", capital = "Colima",
            north = 19.52, south = 18.68, east = -103.48, west = -104.69,
            centerLat = 19.2452, centerLon = -103.7241, estimatedSizeMb = 34,
            majorCities = listOf(
                MexicoCityPoint("Colima", 19.2452, -103.7241),
                MexicoCityPoint("Manzanillo", 19.0522, -104.3158),
                MexicoCityPoint("Tecomán", 18.9136, -103.8753)
            )
        ),
        MexicoStateRegion(
            id = "MX-DUR", name = "Durango", capital = "Victoria de Durango",
            north = 26.84, south = 22.34, east = -102.47, west = -107.21,
            centerLat = 24.0277, centerLon = -104.6532, estimatedSizeMb = 88,
            majorCities = listOf(
                MexicoCityPoint("Durango", 24.0277, -104.6532),
                MexicoCityPoint("Gómez Palacio", 25.5698, -103.4958),
                MexicoCityPoint("Lerdo", 25.5367, -103.5244)
            )
        ),
        MexicoStateRegion(
            id = "MX-MEX", name = "Estado de México", capital = "Toluca de Lerdo",
            north = 20.29, south = 18.36, east = -98.59, west = -100.61,
            centerLat = 19.2826, centerLon = -99.6557, estimatedSizeMb = 112,
            majorCities = listOf(
                MexicoCityPoint("Toluca", 19.2826, -99.6557),
                MexicoCityPoint("Ecatepec", 19.6018, -99.0507),
                MexicoCityPoint("Naucalpan / Satélite", 19.4785, -99.2396),
                MexicoCityPoint("Tlalnepantla", 19.5367, -99.1948),
                MexicoCityPoint("Texcoco", 19.5119, -98.8829),
                MexicoCityPoint("Valle de Bravo", 19.1951, -100.1327)
            )
        ),
        MexicoStateRegion(
            id = "MX-GUA", name = "Guanajuato", capital = "Guanajuato",
            north = 21.84, south = 19.91, east = -99.67, west = -102.10,
            centerLat = 21.1221, centerLon = -101.6821, estimatedSizeMb = 86,
            majorCities = listOf(
                MexicoCityPoint("León", 21.1221, -101.6821),
                MexicoCityPoint("Guanajuato", 21.0190, -101.2574),
                MexicoCityPoint("Irapuato", 20.6767, -101.3563),
                MexicoCityPoint("Celaya", 20.5235, -100.8157),
                MexicoCityPoint("Salamanca", 20.5739, -101.1957),
                MexicoCityPoint("San Miguel de Allende", 20.9144, -100.7452)
            )
        ),
        MexicoStateRegion(
            id = "MX-GRO", name = "Guerrero", capital = "Chilpancingo",
            north = 18.89, south = 16.31, east = -98.00, west = -102.19,
            centerLat = 16.8531, centerLon = -99.8237, estimatedSizeMb = 84,
            majorCities = listOf(
                MexicoCityPoint("Acapulco", 16.8531, -99.8237),
                MexicoCityPoint("Chilpancingo", 17.5506, -99.5058),
                MexicoCityPoint("Zihuatanejo", 17.6417, -101.5521),
                MexicoCityPoint("Taxco", 18.5564, -99.6051),
                MexicoCityPoint("Iguala", 18.3444, -99.5397)
            )
        ),
        MexicoStateRegion(
            id = "MX-HID", name = "Hidalgo", capital = "Pachuca de Soto",
            north = 21.39, south = 19.59, east = -97.98, west = -99.86,
            centerLat = 20.1011, centerLon = -98.7591, estimatedSizeMb = 68,
            majorCities = listOf(
                MexicoCityPoint("Pachuca", 20.1011, -98.7591),
                MexicoCityPoint("Tulancingo", 20.0836, -98.3633),
                MexicoCityPoint("Tula de Allende", 20.0522, -99.3422)
            )
        ),
        MexicoStateRegion(
            id = "MX-JAL", name = "Jalisco", capital = "Guadalajara",
            north = 22.75, south = 18.92, east = -101.51, west = -105.70,
            centerLat = 20.6597, centerLon = -103.3496, estimatedSizeMb = 124,
            majorCities = listOf(
                MexicoCityPoint("Guadalajara", 20.6597, -103.3496),
                MexicoCityPoint("Zapopan", 20.7214, -103.3918),
                MexicoCityPoint("Puerto Vallarta", 20.6534, -105.2253),
                MexicoCityPoint("Tepatitlán", 20.8169, -102.7636),
                MexicoCityPoint("Lagos de Moreno", 21.3569, -101.9333),
                MexicoCityPoint("Ciudad Guzmán", 19.7047, -103.4617)
            )
        ),
        MexicoStateRegion(
            id = "MX-MIC", name = "Michoacán", capital = "Morelia",
            north = 20.39, south = 17.91, east = -100.06, west = -103.74,
            centerLat = 19.7060, centerLon = -101.1950, estimatedSizeMb = 96,
            majorCities = listOf(
                MexicoCityPoint("Morelia", 19.7060, -101.1950),
                MexicoCityPoint("Uruapan", 19.4208, -102.0628),
                MexicoCityPoint("Zamora", 19.9856, -102.2839),
                MexicoCityPoint("Lázaro Cárdenas", 17.9583, -102.1892),
                MexicoCityPoint("Pátzcuaro", 19.5159, -101.6089)
            )
        ),
        MexicoStateRegion(
            id = "MX-MOR", name = "Morelos", capital = "Cuernavaca",
            north = 19.13, south = 18.33, east = -98.63, west = -99.50,
            centerLat = 18.9242, centerLon = -99.2216, estimatedSizeMb = 44,
            majorCities = listOf(
                MexicoCityPoint("Cuernavaca", 18.9242, -99.2216),
                MexicoCityPoint("Cuautla", 18.8122, -98.9558),
                MexicoCityPoint("Tepoztlán", 18.9847, -99.0931),
                MexicoCityPoint("Tequesquitengo", 18.6167, -99.2667)
            )
        ),
        MexicoStateRegion(
            id = "MX-NAY", name = "Nayarit", capital = "Tepic",
            north = 23.08, south = 20.60, east = -103.72, west = -105.77,
            centerLat = 21.5042, centerLon = -104.8946, estimatedSizeMb = 58,
            majorCities = listOf(
                MexicoCityPoint("Tepic", 21.5042, -104.8946),
                MexicoCityPoint("Nuevo Vallarta / Bahía de Banderas", 20.7019, -105.2947),
                MexicoCityPoint("Sayulita", 20.8689, -105.4408)
            )
        ),
        MexicoStateRegion(
            id = "MX-NLE", name = "Nuevo León", capital = "Monterrey",
            north = 27.80, south = 23.16, east = -98.42, west = -101.21,
            centerLat = 25.6866, centerLon = -100.3161, estimatedSizeMb = 108,
            majorCities = listOf(
                MexicoCityPoint("Monterrey", 25.6866, -100.3161),
                MexicoCityPoint("San Pedro Garza García", 25.6572, -100.4025),
                MexicoCityPoint("Guadalupe", 25.6768, -100.2565),
                MexicoCityPoint("Apodaca", 25.7817, -100.1883),
                MexicoCityPoint("Linares", 24.8583, -99.5678)
            )
        ),
        MexicoStateRegion(
            id = "MX-OAX", name = "Oaxaca", capital = "Oaxaca de Juárez",
            north = 18.66, south = 15.65, east = -93.87, west = -98.56,
            centerLat = 17.0732, centerLon = -96.7266, estimatedSizeMb = 98,
            majorCities = listOf(
                MexicoCityPoint("Oaxaca de Juárez", 17.0732, -96.7266),
                MexicoCityPoint("Puerto Escondido", 15.8720, -97.0767),
                MexicoCityPoint("Huatulco", 15.7686, -96.1342),
                MexicoCityPoint("Salina Cruz", 16.1825, -95.1958),
                MexicoCityPoint("Tuxtepec", 18.0861, -96.1239)
            )
        ),
        MexicoStateRegion(
            id = "MX-PUE", name = "Puebla", capital = "Heroica Puebla de Zaragoza",
            north = 20.84, south = 17.86, east = -96.72, west = -99.07,
            centerLat = 19.0414, centerLon = -98.2063, estimatedSizeMb = 88,
            majorCities = listOf(
                MexicoCityPoint("Puebla", 19.0414, -98.2063),
                MexicoCityPoint("Cholula", 19.0631, -98.3061),
                MexicoCityPoint("Tehuacán", 18.4619, -97.3928),
                MexicoCityPoint("Atlixco", 18.9089, -98.4319)
            )
        ),
        MexicoStateRegion(
            id = "MX-QUE", name = "Querétaro", capital = "Santiago de Querétaro",
            north = 21.67, south = 20.01, east = -99.04, west = -100.60,
            centerLat = 20.5888, centerLon = -100.3899, estimatedSizeMb = 62,
            majorCities = listOf(
                MexicoCityPoint("Querétaro", 20.5888, -100.3899),
                MexicoCityPoint("San Juan del Río", 20.3889, -99.9961),
                MexicoCityPoint("Tequisquiapan", 20.5225, -99.8919),
                MexicoCityPoint("Bernal", 20.7411, -99.9411)
            )
        ),
        MexicoStateRegion(
            id = "MX-ROO", name = "Quintana Roo", capital = "Chetumal",
            north = 21.61, south = 17.89, east = -86.71, west = -89.30,
            centerLat = 21.1619, centerLon = -86.8515, estimatedSizeMb = 76,
            majorCities = listOf(
                MexicoCityPoint("Cancún", 21.1619, -86.8515),
                MexicoCityPoint("Playa del Carmen", 20.6296, -87.0739),
                MexicoCityPoint("Tulum", 20.2114, -87.4654),
                MexicoCityPoint("Chetumal", 18.5002, -88.2961),
                MexicoCityPoint("Cozumel", 20.5083, -86.9458)
            )
        ),
        MexicoStateRegion(
            id = "MX-SLP", name = "San Luis Potosí", capital = "San Luis Potosí",
            north = 24.49, south = 21.16, east = -98.33, west = -102.30,
            centerLat = 22.1565, centerLon = -100.9855, estimatedSizeMb = 86,
            majorCities = listOf(
                MexicoCityPoint("San Luis Potosí", 22.1565, -100.9855),
                MexicoCityPoint("Ciudad Valles", 21.9839, -99.0156),
                MexicoCityPoint("Matehuala", 23.6528, -100.6444),
                MexicoCityPoint("Río Verde", 21.9308, -99.9936)
            )
        ),
        MexicoStateRegion(
            id = "MX-SIN", name = "Sinaloa", capital = "Culiacán Rosales",
            north = 27.04, south = 22.47, east = -105.39, west = -109.45,
            centerLat = 24.8091, centerLon = -107.3940, estimatedSizeMb = 84,
            majorCities = listOf(
                MexicoCityPoint("Culiacán", 24.8091, -107.3940),
                MexicoCityPoint("Mazatlán", 23.2494, -106.4111),
                MexicoCityPoint("Los Mochis", 25.7905, -108.9937),
                MexicoCityPoint("Guasave", 25.5744, -108.4675)
            )
        ),
        MexicoStateRegion(
            id = "MX-SON", name = "Sonora", capital = "Hermosillo",
            north = 32.49, south = 26.29, east = -108.42, west = -115.05,
            centerLat = 29.0729, centerLon = -110.9559, estimatedSizeMb = 118,
            majorCities = listOf(
                MexicoCityPoint("Hermosillo", 29.0729, -110.9559),
                MexicoCityPoint("Ciudad Obregón", 27.4828, -109.9304),
                MexicoCityPoint("Nogales", 31.3086, -110.9422),
                MexicoCityPoint("Guaymas / San Carlos", 27.9192, -110.8975),
                MexicoCityPoint("Puerto Peñasco", 31.3172, -113.5369)
            )
        ),
        MexicoStateRegion(
            id = "MX-TAB", name = "Tabasco", capital = "Villahermosa",
            north = 18.65, south = 17.25, east = -90.99, west = -94.13,
            centerLat = 17.9892, centerLon = -92.9475, estimatedSizeMb = 58,
            majorCities = listOf(
                MexicoCityPoint("Villahermosa", 17.9892, -92.9475),
                MexicoCityPoint("Cárdenas", 17.9903, -93.3756),
                MexicoCityPoint("Comalcalco", 18.2614, -93.2244)
            )
        ),
        MexicoStateRegion(
            id = "MX-TAM", name = "Tamaulipas", capital = "Ciudad Victoria",
            north = 27.68, south = 22.21, east = -97.14, west = -100.14,
            centerLat = 22.2331, centerLon = -97.8611, estimatedSizeMb = 94,
            majorCities = listOf(
                MexicoCityPoint("Tampico", 22.2331, -97.8611),
                MexicoCityPoint("Reynosa", 26.0508, -98.2979),
                MexicoCityPoint("Matamoros", 25.8690, -97.5027),
                MexicoCityPoint("Nuevo Laredo", 27.4763, -99.5164),
                MexicoCityPoint("Ciudad Victoria", 23.7369, -99.1411)
            )
        ),
        MexicoStateRegion(
            id = "MX-TLA", name = "Tlaxcala", capital = "Tlaxcala de Xicohténcatl",
            north = 19.73, south = 19.10, east = -97.62, west = -98.71,
            centerLat = 19.3182, centerLon = -98.2375, estimatedSizeMb = 30,
            majorCities = listOf(
                MexicoCityPoint("Tlaxcala", 19.3182, -98.2375),
                MexicoCityPoint("Apizaco", 19.4150, -98.1400),
                MexicoCityPoint("Huamantla", 19.3142, -97.9233)
            )
        ),
        MexicoStateRegion(
            id = "MX-VER", name = "Veracruz", capital = "Xalapa-Enríquez",
            north = 22.47, south = 17.13, east = -93.61, west = -98.68,
            centerLat = 19.1738, centerLon = -96.1342, estimatedSizeMb = 116,
            majorCities = listOf(
                MexicoCityPoint("Puerto de Veracruz / Boca del Río", 19.1738, -96.1342),
                MexicoCityPoint("Xalapa", 19.5438, -96.9102),
                MexicoCityPoint("Coatzacoalcos", 18.1444, -94.4375),
                MexicoCityPoint("Córdoba", 18.8842, -96.9256),
                MexicoCityPoint("Orizaba", 18.8506, -97.1036),
                MexicoCityPoint("Poza Rica", 20.5333, -97.4500)
            )
        ),
        MexicoStateRegion(
            id = "MX-YUC", name = "Yucatán", capital = "Mérida",
            north = 21.63, south = 19.55, east = -87.53, west = -90.41,
            centerLat = 20.9674, centerLon = -89.5926, estimatedSizeMb = 72,
            majorCities = listOf(
                MexicoCityPoint("Mérida", 20.9674, -89.5926),
                MexicoCityPoint("Progreso", 21.2817, -89.6650),
                MexicoCityPoint("Valladolid", 20.6896, -88.2022)
            )
        ),
        MexicoStateRegion(
            id = "MX-ZAC", name = "Zacatecas", capital = "Zacatecas",
            north = 25.13, south = 21.04, east = -100.74, west = -104.35,
            centerLat = 22.7709, centerLon = -102.5832, estimatedSizeMb = 78,
            majorCities = listOf(
                MexicoCityPoint("Zacatecas", 22.7709, -102.5832),
                MexicoCityPoint("Fresnillo", 23.1747, -102.8686),
                MexicoCityPoint("Guadalupe", 22.7469, -102.5186)
            )
        )
    )

    data class PlaceSearchResult(
        val displayName: String,
        val stateName: String,
        val latitude: Double,
        val longitude: Double
    )

    fun searchStates(query: String): List<MexicoStateRegion> {
        val norm = normalize(query)
        if (norm.isEmpty()) return ALL_32_STATES
        return ALL_32_STATES.filter { st ->
            normalize(st.name).contains(norm) ||
                normalize(st.capital).contains(norm) ||
                st.majorCities.any { normalize(it.name).contains(norm) }
        }
    }

    fun searchOfflinePlaces(query: String, limit: Int = 20): List<PlaceSearchResult> {
        val norm = normalize(query)
        val out = mutableListOf<PlaceSearchResult>()
        for (state in ALL_32_STATES) {
            for (city in state.majorCities) {
                if (norm.isEmpty() ||
                    normalize(city.name).contains(norm) ||
                    normalize(state.name).contains(norm)
                ) {
                    out += PlaceSearchResult(
                        displayName = city.name,
                        stateName = state.name,
                        latitude = city.latitude,
                        longitude = city.longitude
                    )
                    if (out.size >= limit) return out
                }
            }
        }
        return out
    }

    private fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
    }
}
