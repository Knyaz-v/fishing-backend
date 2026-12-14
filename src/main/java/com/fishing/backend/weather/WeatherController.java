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
import java.util.*;

import static org.springframework.util.StringUtils.capitalize;

@RestController
@RequestMapping("/api/v1/water-bodies/{id}/weather")
@RequiredArgsConstructor
@Tag(name = "Погода", description = "Прогноз погоды для водоёма")
public class WeatherController {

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
        Map<Integer, WeatherForecastResponse.DailyPart> partsMap = new LinkedHashMap<>();
        String[] partNames = {"Утром", "Днём", "Вечером", "Ночью"};
        // Интервалы часов для частей суток: утро 06–11, день 12–17, вечер 18–23, ночь 00–05
        int[][] ranges = {{6, 12}, {12, 18}, {18, 24}, {0, 6}};

        for (int i = 0; i < times.size(); i++) {
            // Формат времени от Open-Meteo — ISO-строка вида YYYY-MM-DDTHH:mm
            LocalDate d = LocalDate.parse(times.get(i).asString().substring(0, 10));
            if (d.isBefore(today) || d.isAfter(endDate)) continue;

            // При переходе на новый день сохраняем накопленные части суток предыдущего дня
            if (currentDate == null || !d.equals(currentDate)) {
                if (currentDate != null && !partsMap.isEmpty()) {
                    days.add(buildDayForecast(currentDate, today, new ArrayList<>(partsMap.values())));
                }
                currentDate = d;
                // LinkedHashMap сохраняет порядок добавления частей суток по мере обхода часов
                partsMap = new LinkedHashMap<>();
            }
            int hour = Integer.parseInt(times.get(i).asString().substring(11, 13));
            for (int p = 0; p < 4; p++) {
                if (hour >= ranges[p][0] && hour < ranges[p][1]) {
                    // Берём первый попавшийся час интервала в качестве представителя части суток
                    if (!partsMap.containsKey(p)) {
                        // Актуальный Kp имеет смысл только для сегодняшнего дня; для остальных дней оставляем null
                        Double slotKp = d.equals(today) ? currentKpIndex : null;
                        partsMap.put(p, new WeatherForecastResponse.DailyPart(
                                partNames[p],
                                temps.get(i).asDouble(),
                                weatherCodeToDescription(codes.get(i).asInt()),
                                winds.get(i).asDouble(),
                                windDirectionToText(windDirs.get(i).asInt()),
                                hums.get(i).asInt(),
                                pressures.get(i).asInt(),
                                slotKp
                        ));
                    }
                    break;
                }
            }
        }
        // Сбрасываем в список последний обработанный день после завершения цикла
        if (currentDate != null && !partsMap.isEmpty()) {
            days.add(buildDayForecast(currentDate, today, new ArrayList<>(partsMap.values())));
        }
        return days;
    }

    private WeatherForecastResponse.DayForecast buildDayForecast(
            LocalDate date,
            LocalDate today,
            List<WeatherForecastResponse.DailyPart> parts
    ) {
        String label;
        if (date.equals(today)) {
            label = "Сегодня, " + date.getDayOfMonth() + " " + date.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.of("ru"));
        } else if (date.equals(today.plusDays(1))) {
            label = "Завтра, " + date.getDayOfMonth() + " " + date.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.of("ru"));
        } else {
            String dayName = date.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, Locale.of("ru"));
            label = capitalize(dayName) + ", " + date.getDayOfMonth() + " " + date.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.of("ru"));
        }
        return new WeatherForecastResponse.DayForecast(label, date, parts);
    }

    // Преобразует числовые коды погоды WMO (Open-Meteo weather_code) в читаемое описание на русском
    private String weatherCodeToDescription(int code) {
        return switch (code) {
            case 0 -> "Ясно";
            case 1 -> "Преимущественно ясно";
            case 2 -> "Переменная облачность";
            case 3 -> "Пасмурно";
            case 45 -> "Туман";
            case 48 -> "Изморозь (туман с образованием инея)";
            case 51 -> "Слабая морось";
            case 53 -> "Умеренная морось";
            case 55 -> "Сильная морось";
            case 56 -> "Слабая замерзающая морось";
            case 57 -> "Сильная замерзающая морось";
            case 61 -> "Небольшой дождь";
            case 63 -> "Умеренный дождь";
            case 65 -> "Сильный дождь";
            case 66 -> "Слабый ледяной дождь";
            case 67 -> "Сильный ледяной дождь";
            case 71 -> "Небольшой снегопад";
            case 73 -> "Умеренный снегопад";
            case 75 -> "Сильный снегопад";
            case 77 -> "Снежные зерна";
            case 80 -> "Небольшой ливневый дождь";
            case 81 -> "Умеренный ливневый дождь";
            case 82 -> "Сильный ливневый дождь";
            case 85 -> "Небольшой ливневый снег";
            case 86 -> "Сильный ливневый снег";
            case 95 -> "Гроза";
            case 96 -> "Гроза с небольшим градом";
            case 99 -> "Гроза с сильным градом";
            default -> "Неизвестно";
        };
    }

    // Переводит градусы метеорологического направления ветра (откуда дует) в румбы
    private String windDirectionToText(int degrees) {
        String[] directions = {"С", "СВ", "В", "ЮВ", "Ю", "ЮЗ", "З", "СЗ"};
        // Каждый румб занимает сектор в 45 градусов (360 / 8); % 8 замыкает 360° обратно на "С"
        int idx = (int) Math.round(degrees / 45.0) % 8;
        return directions[idx];
    }
}