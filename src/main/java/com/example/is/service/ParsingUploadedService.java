package com.example.is.service;

import com.example.is.dto.request.*;
import com.example.is.exception.FileImportException;
import jakarta.persistence.EntityManager;
import jakarta.validation.Validator;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.DeserializationFeature;

@Service
public class ParsingUploadedService {
    private final ObjectMapper mapper;
    private final Validator validator;
    private final EntityManager entities;
    private final CoordinatesService coordinates;
    private final EventService events;
    private final PersonService persons;
    private final VenueService venues;
    private final LocationService locations;
    private final TicketService tickets;
    private final UploadedFileStateService states;
    private final ImportHistoryService histories;
    private final ImportFaultInjector faults;

    public ParsingUploadedService(ObjectMapper mapper, Validator validator, EntityManager entities,
            CoordinatesService coordinates, EventService events, PersonService persons, VenueService venues,
            LocationService locations, TicketService tickets, UploadedFileStateService states, ImportHistoryService histories,
            ImportFaultInjector faults) {
        this.mapper = mapper;
        this.validator = validator;
        this.entities = entities;
        this.coordinates = coordinates;
        this.events = events;
        this.persons = persons;
        this.venues = venues;
        this.locations = locations;
        this.tickets = tickets;
        this.states = states;
        this.histories = histories;
        this.faults = faults;
    }

    @Transactional(isolation = Isolation.SERIALIZABLE, rollbackFor = Exception.class, timeout = 3600)
    public void parseAndImport(int uploadId, String token, InputStream input) {
        states.lockProcessingFile(uploadId, token);
        int count = 0;
        Set<String> seen = new HashSet<>();
        try (JsonParser parser = mapper.createParser(input)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new FileImportException("Файл должен содержать JSON-объект импорта");
            }
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                if (parser.currentToken() != JsonToken.PROPERTY_NAME) {
                    throw new FileImportException("Неожиданный конец или структура JSON");
                }
                String field = parser.currentName();
                if (!seen.add(field)) {
                    throw new FileImportException("Повторяющийся раздел: " + field);
                }
                parser.nextToken();
                int added = switch (field) {
                    case "coordinates" -> readArray(parser, CoordinatesRequest.class, coordinates::create, field);
                    case "events" -> readArray(parser, EventRequest.class, events::create, field);
                    case "persons" -> readArray(parser, PersonRequest.class, persons::create, field);
                    case "venues" -> readArray(parser, VenueRequest.class, venues::create, field);
                    case "locations" -> readArray(parser, LocationRequest.class, locations::create, field);
                    case "tickets" -> readArray(parser, TicketRequest.class, tickets::create, field);
                    default -> throw new FileImportException("Неизвестный раздел: " + field);
                };
                count = Math.addExact(count, added);
            }
            if (parser.nextToken() != null) {
                throw new FileImportException("После JSON-объекта обнаружены лишние данные");
            }
        } catch (tools.jackson.core.JacksonException invalidJson) {
            throw new FileImportException("Некорректный JSON: " + invalidJson.getMessage());
        }
        entities.flush();
        states.markImported(uploadId, token);
        histories.completeProcessing(uploadId, count);
    }

    private <T> int readArray(JsonParser parser, Class<T> type, Consumer<T> save, String field) {
        if (parser.currentToken() == JsonToken.VALUE_NULL) {
            return 0;
        }

        if (parser.currentToken() != JsonToken.START_ARRAY) {
            throw new FileImportException("Раздел " + field + " должен быть массивом");
        }

        int count = 0;
        var reader = mapper.readerFor(type).without(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (Thread.currentThread().isInterrupted()) {
                throw new FileImportException("Обработка прервана");
            }
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                throw new FileImportException("Ожидается объект в " + field + "[" + count + "]");
            }
            T item = reader.readValue(parser);
            var violations = validator.validate(item);
            if (!violations.isEmpty()) {
                var violation = violations.iterator().next();
                throw new FileImportException(field + "[" + count + "]." + violation.getPropertyPath()
                        + ": " + violation.getMessage());
            }
            save.accept(item);
            count = Math.incrementExact(count);
            faults.afterObject(count);
            if (count % 100 == 0) {
                entities.flush();
                entities.clear();
            }
        }
        return count;
    }
}
