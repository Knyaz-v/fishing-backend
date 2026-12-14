package com.fishing.backend.weather;

import com.fishing.backend.waterbody.WaterBodyEntity;
import com.fishing.backend.waterbody.WaterBodyRepository;
import com.fishing.backend.weather.dto.WeatherForecastResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.*;

import static com.fishing.backend.weather.WeatherUtils.weatherCodeToDescription;
import static com.fishing.backend.weather.WeatherUtils.windDirectionToText;
import static org.springframework.util.StringUtils.capitalize;

@RestController
@RequestMapping("/api/v1/water-bodies/{id}/weather")
@RequiredArgsConstructor
@Tag(name = "Погода", description = "Прогноз погоды для водоёма")
public class WeatherController {

    private static final Locale RU_LOCALE = Locale.of("ru");
    private static final DateTimeFormatter DAY_MONTH_FORMATTER = DateTimeFormatter.ofPattern("d MMMM", RU_LOCALE);

    // Порядок частей суток в ответе: утро 06–11, день 12–17, вечер 18–23, ночь 00–05
    private static final String[] PART_NAMES = {"Утром", "Днём", "Вечером", "Ночью"};
    private static final int[][] PART_RANGES = {{6, 12}, {12, 18}, {18, 24}, {0, 6}};

    private final WeatherService weatherService;
    private final WaterBodyRepository waterBodyRepo;
    private final ObjectMapper objectMapper;

    @GetMapping
    @Operation(summary = "Прогноз погоды на 7 дней для водоёма")
    public WeatherForecastResponse getForecast(@PathVariable Long id) {
        WaterBodyEntity waterBody = waterBodyRepo.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Water body not found"));

        // Не публикуемые водоёмы скрываем так же, как несуществующие
        if (!waterBody.isPublished()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Water body not found");
        }

        // В JTS Point широта хранится в Y, долгота — в X
        double lat = waterBody.getLocation().getY();
        double lon = waterBody.getLocation().getX();

        // Диапазон из 7 дней включительно: сегодня + следующие 6 дней
        LocalDate today = LocalDate.now();
        LocalDate endDate = today.plusDays(6);

        String weatherJson = weatherService.getWeatherForecast(lat, lon, today, endDate);
        if (weatherJson == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Weather service unavailable");
        }

        Double currentKpIndex = weatherService.getCurrentKpIndex();

        try {
            JsonNode root = objectMapper.readTree(weatherJson);
            JsonNode current = root.get("current");
            JsonNode hourly = root.get("hourly");

            WeatherForecastResponse.CurrentWeather currentWeather = new WeatherForecastResponse.CurrentWeather(
                    current.get("temperature_2m").asDouble(),
                    current.get("apparent_temperature").asDouble(),
                    weatherCodeToDescription(current.get("weather_code").asInt()),
                    current.get("wind_speed_10m").asDouble(),
                    windDirectionToText(current.get("wind_direction_10m").asInt()),
                    current.get("relative_humidity_2m").asInt(),
                    current.get("pressure_msl").asInt(),
                    currentKpIndex
            );

            List<WeatherForecastResponse.DayForecast> days = parseDayForecast(hourly, today, endDate, currentKpIndex);

            return new WeatherForecastResponse(id, waterBody.getName(), currentWeather, days);

        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to parse weather forecast");
        }
    }

    private List<WeatherForecastResponse.DayForecast> parseDayForecast(
            JsonNode hourly,
            LocalDate today,
            LocalDate endDate,
            Double currentKpIndex
    ) {
        JsonNode times = hourly.get("time");
        JsonNode temps = hourly.get("temperature_2m");
        JsonNode codes = hourly.get("weather_code");
        JsonNode winds = hourly.get("wind_speed_10m");
        // Выносим массив направления ветра заранее, чтобы не обращаться к hourly по ключу на каждом часу
        JsonNode windDirs = hourly.get("wind_direction_10m");
        JsonNode hums = hourly.get("relative_humidity_2m");
        JsonNode pressures = hourly.get("pressure_msl");

        List<WeatherForecastResponse.DayForecast> days = new ArrayList<>();
        LocalDate currentDate = null;
        Map<Integer, PartAccumulator> accumulators = new HashMap<>();

        for (int i = 0; i < times.size(); i++) {
            // Формат времени от Open-Meteo — ISO-строка вида YYYY-MM-DDTHH:mm
            LocalDate d = LocalDate.parse(times.get(i).asString().substring(0, 10));
            if (d.isBefore(today) || d.isAfter(endDate)) continue;

            // При переходе на новый день сохраняем накопленные части суток предыдущего дня
            if (currentDate == null || !d.equals(currentDate)) {
                if (currentDate != null && !accumulators.isEmpty()) {
                    days.add(buildDayForecast(currentDate, today, buildOrderedParts(accumulators, currentDate)));
                }
                currentDate = d;
                accumulators = new HashMap<>();
            }

            int hour = Integer.parseInt(times.get(i).asString().substring(11, 13));
            for (int p = 0; p < PART_RANGES.length; p++) {
                if (hour >= PART_RANGES[p][0] && hour < PART_RANGES[p][1]) {
                    accumulators
                            .computeIfAbsent(p, k -> new PartAccumulator())
                            .add(
                                    temps.get(i).asDouble(),
                                    codes.get(i).asInt(),
                                    winds.get(i).asDouble(),
                                    windDirs.get(i).asInt(),
                                    hums.get(i).asInt(),
                                    pressures.get(i).asInt()
                            );
                    break;
                }
            }
        }

        // Сбрасываем в список последний обработанный день после завершения цикла
        if (currentDate != null && !accumulators.isEmpty()) {
            days.add(buildDayForecast(currentDate, today, buildOrderedParts(accumulators, currentDate)));
        }
        return days;
    }

    private List<WeatherForecastResponse.DailyPart> buildOrderedParts(
            Map<Integer, PartAccumulator> accumulators,
            LocalDate date
    ) {
        List<WeatherForecastResponse.DailyPart> parts = new ArrayList<>();
        // Проходим индексы 0..3 строго в заданном порядке: Утром, Днём, Вечером, Ночью
        for (int p = 0; p < PART_NAMES.length; p++) {
            PartAccumulator acc = accumulators.get(p);
            if (acc != null && acc.count > 0) {
                parts.add(acc.toDailyPart(PART_NAMES[p], date));
            }
        }
        return parts;
    }

    private WeatherForecastResponse.DayForecast buildDayForecast(
            LocalDate date,
            LocalDate today,
            List<WeatherForecastResponse.DailyPart> parts
    ) {
        String formattedDate = date.format(DAY_MONTH_FORMATTER);
        String label;
        if (date.equals(today)) {
            label = "Сегодня, " + formattedDate;
        } else if (date.equals(today.plusDays(1))) {
            label = "Завтра, " + formattedDate;
        } else {
            String dayName = date.getDayOfWeek().getDisplayName(TextStyle.FULL, RU_LOCALE);
            label = capitalize(dayName) + ", " + formattedDate;
        }
        return new WeatherForecastResponse.DayForecast(label, date, parts);
    }

    private static final class PartAccumulator {
        private int count;
        private double tempSum;
        private double windSum;
        private double windSinSum;
        private double windCosSum;
        private long humSum;
        private long pressureSum;
        private final Map<Integer, Integer> codeCounts = new LinkedHashMap<>();

        void add(double temp, int code, double windSpeed, int windDirDeg, int humidity, int pressure) {
            count++;
            tempSum += temp;
            windSum += windSpeed;
            double rad = Math.toRadians(windDirDeg);
            windSinSum += Math.sin(rad);
            windCosSum += Math.cos(rad);
            humSum += humidity;
            pressureSum += pressure;
            codeCounts.merge(code, 1, Integer::sum);
        }

        WeatherForecastResponse.DailyPart toDailyPart(String partName, LocalDate date) {
            double avgTemp = Math.round((tempSum / count) * 10.0) / 10.0;
            double avgWind = Math.round((windSum / count) * 10.0) / 10.0;
            int avgHumidity = (int) Math.round((double) humSum / count);
            int avgPressure = (int) Math.round((double) pressureSum / count);

            int dominantCode = codeCounts.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .map(Map.Entry::getKey)
                    .orElse(0);

            double meanAngleRad = Math.atan2(windSinSum / count, windCosSum / count);
            int avgWindDeg = (int) Math.round(Math.toDegrees(meanAngleRad));
            if (avgWindDeg < 0) {
                avgWindDeg += 360;
            }

            return new WeatherForecastResponse.DailyPart(
                    partName,
                    avgTemp,
                    weatherCodeToDescription(dominantCode),
                    avgWind,
                    windDirectionToText(avgWindDeg),
                    avgHumidity,
                    avgPressure,
                    null
            );
        }
    }
}