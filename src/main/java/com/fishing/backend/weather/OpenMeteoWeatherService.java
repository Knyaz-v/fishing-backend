package com.fishing.backend.weather;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.fishing.backend.weather.WeatherUtils.weatherCodeToDescription;
import static com.fishing.backend.weather.WeatherUtils.windDirectionToText;

@Service
public class OpenMeteoWeatherService implements WeatherService {

    private static final String FORECAST_URL = "https://api.open-meteo.com/v1/forecast";
    private static final String ARCHIVE_URL = "https://archive-api.open-meteo.com/v1/archive";
    private static final String NOAA_KP_URL = "https://services.swpc.noaa.gov/products/noaa-planetary-k-index.json";

    // Отдельные клиенты под каждый внешний источник, чтобы не пересобирать их при каждом вызове
    private final RestClient forecastClient = RestClient.builder().baseUrl(FORECAST_URL).build();
    private final RestClient archiveClient = RestClient.builder().baseUrl(ARCHIVE_URL).build();
    private final RestClient noaaClient = RestClient.builder().baseUrl(NOAA_KP_URL).build();
    private final ObjectMapper objectMapper;

    public OpenMeteoWeatherService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    @Cacheable(
            value = "weatherSnapshot",
            // Округляем координаты до сотых градуса и время до часа, чтобы близкие точки и моменты одного часа попадали в один ключ кеша
            key = "T(java.lang.Math).round(#lat * 100.0) + '_' + T(java.lang.Math).round(#lon * 100.0) + '_' + #dateTime.truncatedTo(T(java.time.temporal.ChronoUnit).HOURS)",
            unless = "#result == null"
    )
    public String getWeatherSnapshot(double lat, double lon, LocalDateTime dateTime) {
        try {
            // Архив Open-Meteo запрашивается по календарной дате (YYYY-MM-DD), а не по точному времени
            String date = dateTime.format(DateTimeFormatter.ISO_LOCAL_DATE);
            return archiveClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .queryParam("latitude", lat)
                            .queryParam("longitude", lon)
                            .queryParam("hourly", "temperature_2m,wind_speed_10m,pressure_msl")
                            .queryParam("start_date", date)
                            .queryParam("end_date", date)
                            .queryParam("timezone", "auto")
                            .build())
                    .retrieve()
                    .body(String.class);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    @Cacheable(
            value = "weatherForecast",
            key = "T(java.lang.Math).round(#lat * 100.0) + '_' + T(java.lang.Math).round(#lon * 100.0) + '_' + #startDate + '_' + #endDate",
            unless = "#result == null"
    )
    public String getWeatherForecast(double lat, double lon, LocalDate startDate, LocalDate endDate) {
        try {
            // Запрашиваем одновременно текущие показатели (current) и почасовой ряд (hourly) в м/с
            return forecastClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .queryParam("latitude", lat)
                            .queryParam("longitude", lon)
                            .queryParam("hourly", "temperature_2m,apparent_temperature,weather_code,wind_speed_10m,wind_direction_10m,relative_humidity_2m,pressure_msl")
                            .queryParam("current", "temperature_2m,apparent_temperature,weather_code,wind_speed_10m,wind_direction_10m,relative_humidity_2m,pressure_msl")
                            .queryParam("start_date", startDate.toString())
                            .queryParam("end_date", endDate.toString())
                            .queryParam("timezone", "auto")
                            .queryParam("wind_speed_unit", "ms")
                            .build())
                    .retrieve()
                    .body(String.class);
        } catch (Exception e) {
            return null;
        }
    }

    // Кешируем Kp без параметров, так как планетарный индекс глобальный и не зависит от координат
    @Override
    @Cacheable(value = "noaaKpIndex", unless = "#result == null")
    public Double getCurrentKpIndex() {
        try {
            String kpJson = noaaClient.get().retrieve().body(String.class);
            if (kpJson == null || kpJson.isBlank()) {
                return null;
            }
            JsonNode root = objectMapper.readTree(kpJson);
            if (!root.isArray() || root.isEmpty()) {
                return null;
            }
            // NOAA отдаёт массив объектов вида {"time_tag": "...", "Kp": 2.67, ...}; берём последнее валидное "Kp"
            for (int i = root.size() - 1; i >= 0; i--) {
                JsonNode item = root.get(i);
                if (item != null && item.isObject()) {
                    Double parsed = extractKpValue(item.get("Kp"));
                    if (parsed != null) {
                        return parsed;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        // Не подменяем отсутствующие данные выдуманным числом, чтобы не вводить в заблуждение
        return null;
    }

    // Безопасно достаёт число Kp из числового или строкового узла JSON
    private Double extractKpValue(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.asDouble();
        }
        // В Jackson 3 строковое содержимое узла читается через asString(...)
        String text = node.asString("").trim();
        if (text.isEmpty() || "null".equalsIgnoreCase(text) || "nan".equalsIgnoreCase(text)) {
            return null;
        }
        try {
            return Double.parseDouble(text.replace(',', '.'));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    @Cacheable(
            value = "weatherSnapshotAtTime",
            key = "T(java.lang.Math).round(#lat * 100.0) + '_' + T(java.lang.Math).round(#lon * 100.0) + '_' + #dateTime.truncatedTo(T(java.time.temporal.ChronoUnit).HOURS)",
            unless = "#result == null"
    )
    public String getWeatherSnapshotAtTime(double lat, double lon, LocalDateTime dateTime) {
        try {
            String date = dateTime.format(DateTimeFormatter.ISO_LOCAL_DATE);
            String json = archiveClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .queryParam("latitude", lat)
                            .queryParam("longitude", lon)
                            .queryParam("hourly", "temperature_2m,weather_code,wind_speed_10m,wind_direction_10m,relative_humidity_2m,pressure_msl")
                            .queryParam("start_date", date)
                            .queryParam("end_date", date)
                            .queryParam("timezone", "auto")
                            .queryParam("wind_speed_unit", "ms")
                            .build())
                    .retrieve()
                    .body(String.class);

            if (json == null) return null;

            JsonNode root = objectMapper.readTree(json);
            JsonNode hourly = root.get("hourly");
            JsonNode times = hourly.get("time");
            JsonNode temps = hourly.get("temperature_2m");
            JsonNode codes = hourly.get("weather_code");
            JsonNode winds = hourly.get("wind_speed_10m");
            JsonNode windDirs = hourly.get("wind_direction_10m");
            JsonNode hums = hourly.get("relative_humidity_2m");
            JsonNode pressures = hourly.get("pressure_msl");

            // Kp-индекс (глобальный, кэшируется)
            Double kp = getCurrentKpIndex();
            int targetHour = dateTime.getHour();
            for (int i = 0; i < times.size(); i++) {
                int hour = Integer.parseInt(times.get(i).asString().substring(11, 13));
                if (hour == targetHour) {

                    // Формируем JSON с теми же полями, что и CurrentWeather
                    Map<String, Object> snapshot = new LinkedHashMap<>();
                    snapshot.put("temperature", temps.get(i).asDouble());
                    snapshot.put("description", weatherCodeToDescription(codes.get(i).asInt()));
                    snapshot.put("windSpeed", winds.get(i).asDouble());
                    snapshot.put("windDirection", windDirectionToText(windDirs.get(i).asInt()));
                    snapshot.put("humidity", hums.get(i).asInt());
                    snapshot.put("pressure", pressures.get(i).asInt());
                    snapshot.put("kpIndex", kp); // null сериализуется как null

                    return objectMapper.writeValueAsString(snapshot);
                }
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }
}