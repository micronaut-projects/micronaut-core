/*
 * Copyright 2017-2020 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.runtime.converters.time;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.NextMajorVersion;
import io.micronaut.core.annotation.TypeHint;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.MutableConversionService;
import io.micronaut.core.convert.TypeConverterRegistrar;
import io.micronaut.core.convert.format.Format;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.clhm.ConcurrentLinkedHashMap;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.SignStyle;
import java.time.temporal.TemporalAccessor;
import java.time.temporal.TemporalAmount;
import java.time.temporal.TemporalQuery;
import java.util.Date;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;

import static java.time.temporal.ChronoField.DAY_OF_MONTH;
import static java.time.temporal.ChronoField.MONTH_OF_YEAR;
import static java.time.temporal.ChronoField.YEAR;

/**
 * Registers data time converters.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@TypeHint(
    value = {
        Duration.class,
        TemporalAmount.class,
        Instant.class,
        LocalTime.class,
        LocalDate.class,
        LocalDateTime.class,
        MonthDay.class,
        OffsetDateTime.class,
        OffsetTime.class,
        Period.class,
        Year.class,
        YearMonth.class,
        ZonedDateTime.class,
        ZoneId.class,
        ZoneOffset.class
    },
    accessType = TypeHint.AccessType.ALL_PUBLIC
)
@Internal
public class TimeConverterRegistrar implements TypeConverterRegistrar {

    /**
     * Copy of java.time.Year.PARSER DateTimeFormatter.
     */
    private static final DateTimeFormatter ISO_YEAR = new DateTimeFormatterBuilder()
        .parseLenient()
        .appendValue(YEAR, 1, 10, SignStyle.NORMAL)
        .toFormatter();

    /**
     * Copy of java.time.YearMonth.PARSER DateTimeFormatter.
     */
    private static final DateTimeFormatter ISO_YEAR_MONTH = new DateTimeFormatterBuilder()
        .appendValue(YEAR, 4, 10, SignStyle.EXCEEDS_PAD)
        .appendLiteral('-')
        .appendValue(MONTH_OF_YEAR, 2)
        .toFormatter();

    /**
     * Copy of java.time.MonthDay.PARSER DateTimeFormatter.
     */
    private static final DateTimeFormatter ISO_MONTH_DAY = new DateTimeFormatterBuilder()
        .appendLiteral("--")
        .appendValue(MONTH_OF_YEAR, 2)
        .appendLiteral('-')
        .appendValue(DAY_OF_MONTH, 2)
        .toFormatter();

    private static final int MAX_CACHE_SIZE = 100;
    private final Map<String, DateTimeFormatter> formattersCache = new ConcurrentLinkedHashMap.Builder<String, DateTimeFormatter>()
        .maximumWeightedCapacity(MAX_CACHE_SIZE)
        .build();

    @NextMajorVersion("Consider deletion of LocalDate and LocalDateTime converters")
    @Override
    public void register(MutableConversionService conversionService) {
        final BiFunction<CharSequence, ConversionContext, Optional<Duration>> durationConverter = durationConverter();

        // CharSequence -> Duration
        conversionService.addConverter(
            CharSequence.class,
            Duration.class,
            (object, targetType, context) -> durationConverter.apply(object, context)
        );

        // Integer -> Duration
        conversionService.addConverter(
            Integer.class,
            Duration.class,
            (integer, targetType, context) -> durationConverter.apply(integer.toString(), context)
        );

        final BiFunction<CharSequence, ConversionContext, Optional<Period>> periodConverter = periodConverter();

        // CharSequence -> Period
        conversionService.addConverter(
            CharSequence.class,
            Period.class,
            (object, targetType, context) -> periodConverter.apply(object, context)
        );

        // Integer -> Period
        conversionService.addConverter(
            Integer.class,
            Period.class,
            (integer, targetType, context) -> periodConverter.apply(integer.toString(), context)
        );

        // CharSequence -> TemporalAmount
        conversionService.addConverter(
            CharSequence.class,
            TemporalAmount.class,
            (object, targetType, context) -> {
                var str = object.toString();
                if (str.contains("y")
                    || str.contains("M")
                    || str.contains("w")
                    || str.contains("D")
                ) {
                    return periodConverter.apply(object, context).map(TemporalAmount.class::cast);
                }
                return durationConverter.apply(object, context).map(TemporalAmount.class::cast);
            }
        );

        addTemporalStringConverters(conversionService, Instant.class, DateTimeFormatter.ISO_INSTANT, Instant::from);
        addTemporalStringConverters(conversionService, LocalDate.class, DateTimeFormatter.ISO_LOCAL_DATE, LocalDate::from);
        addTemporalStringConverters(conversionService, LocalDateTime.class, DateTimeFormatter.ISO_LOCAL_DATE_TIME, LocalDateTime::from);
        addTemporalStringConverters(conversionService, OffsetTime.class, DateTimeFormatter.ISO_OFFSET_TIME, OffsetTime::from);
        addTemporalStringConverters(conversionService, OffsetDateTime.class, DateTimeFormatter.ISO_OFFSET_DATE_TIME, OffsetDateTime::from);
        addTemporalStringConverters(conversionService, ZonedDateTime.class, DateTimeFormatter.ISO_ZONED_DATE_TIME, ZonedDateTime::from);

        addTemporalStringConverters(conversionService, YearMonth.class, ISO_YEAR_MONTH, YearMonth::from);
        addTemporalStringConverters(conversionService, Year.class, ISO_YEAR, Year::from);
        addTemporalIntegerConverters(conversionService, Year.class, ISO_YEAR, Year::from);
        addTemporalStringConverters(conversionService, MonthDay.class, ISO_MONTH_DAY, MonthDay::from);
        addTemporalStringConverters(conversionService, LocalTime.class, DateTimeFormatter.ISO_LOCAL_TIME, LocalTime::from);

        conversionService.addConverter(CharSequence.class, ZoneId.class, (object, targetType, context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            try {
                ZoneId result = ZoneId.of(object.toString());
                return Optional.of(result);
            } catch (DateTimeException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });
        conversionService.addConverter(ZoneId.class, CharSequence.class, (object, targetType, context) -> {
            if (Objects.isNull(object)) {
                return Optional.empty();
            }
            return Optional.of(object.toString());
        });

        // java.time -> Date
        addTemporalToDateConverter(conversionService, Instant.class, Function.identity());
        addTemporalToDateConverter(conversionService, OffsetDateTime.class, OffsetDateTime::toInstant);
        addTemporalToDateConverter(conversionService, ZonedDateTime.class, ZonedDateTime::toInstant);
        // these two are a bit icky, but required for yaml parsing compatibility
        // TODO Micronaut 4 Consider deletion
        addTemporalToDateConverter(conversionService, LocalDate.class, ld -> ld.atTime(0, 0).toInstant(ZoneOffset.UTC));
        addTemporalToDateConverter(conversionService, LocalDateTime.class, ldt -> ldt.toInstant(ZoneOffset.UTC));
    }

    private <T extends TemporalAccessor> void addTemporalStringConverters(MutableConversionService conversionService, Class<T> temporalType, DateTimeFormatter isoFormatter, TemporalQuery<T> query) {
        conversionService.addConverter(CharSequence.class, temporalType, (CharSequence object, Class<T> targetType, ConversionContext context) -> {
            if (StringUtils.isEmpty(object)) {
                return Optional.empty();
            }
            // try explicit format first
            Optional<String> format = context.getAnnotationMetadata().stringValue(Format.class);
            if (format.isPresent()) {
                DateTimeFormatter formatter = getFormatter(format.get(), context);
                try {
                    T converted = formatter.parse(object, query);
                    return Optional.of(converted);
                } catch (DateTimeParseException e) {
                    context.reject(object, e);
                    return Optional.empty();
                }
            } else {
                try {
                    T converted = isoFormatter.parse(object, query);
                    return Optional.of(converted);
                } catch (DateTimeParseException ignored) {
                    // not ISO formatted, fall back to RFC 1123 below
                }
            }
            // fall back to RFC 1123 date time for compatibility
            try {
                T result = DateTimeFormatter.RFC_1123_DATE_TIME.parse(object, query);
                return Optional.of(result);
            } catch (DateTimeParseException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });

        conversionService.addConverter(temporalType, CharSequence.class, (object, targetType, context) -> {
            if (Objects.isNull(object)) {
                return Optional.empty();
            }
            // try explicit format first
            Optional<String> format = context.getAnnotationMetadata().stringValue(Format.class);
            if (format.isPresent()) {
                DateTimeFormatter formatter = getFormatter(format.get(), context);
                try {
                    CharSequence converted = formatter.format(object);
                    return Optional.of(converted);
                } catch (DateTimeException e) {
                    context.reject(object, e);
                    return Optional.empty();
                }
            } else {
                try {
                    CharSequence converted = isoFormatter.format(object);
                    return Optional.of(converted);
                } catch (DateTimeException ignored) {
                    // not formattable as ISO, fall back to RFC 1123 below
                }
            }
            // fall back to RFC 1123 date time for compatibility
            try {
                CharSequence converted = DateTimeFormatter.RFC_1123_DATE_TIME.format(object);
                return Optional.of(converted);
            } catch (DateTimeException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });
    }

    private <T extends TemporalAccessor> void addTemporalIntegerConverters(MutableConversionService conversionService, Class<T> temporalType, DateTimeFormatter isoFormatter, TemporalQuery<T> query) {
        conversionService.addConverter(Integer.class, temporalType, (Integer object, Class<T> targetType, ConversionContext context) -> {
            if (Objects.isNull(object)) {
                return Optional.empty();
            }
            // try explicit format first
            Optional<String> format = context.getAnnotationMetadata().stringValue(Format.class);
            if (format.isPresent()) {
                DateTimeFormatter formatter = getFormatter(format.get(), context);
                try {
                    T converted = formatter.parse(object.toString(), query);
                    return Optional.of(converted);
                } catch (DateTimeParseException e) {
                    context.reject(object, e);
                    return Optional.empty();
                }
            } else {
                try {
                    T converted = isoFormatter.parse(object.toString(), query);
                    return Optional.of(converted);
                } catch (DateTimeParseException ignored) {
                    // not ISO formatted, fall back to RFC 1123 below
                }
            }
            // fall back to RFC 1123 date time for compatibility
            try {
                T result = DateTimeFormatter.RFC_1123_DATE_TIME.parse(object.toString(), query);
                return Optional.of(result);
            } catch (DateTimeParseException e) {
                context.reject(object, e);
                return Optional.empty();
            }
        });
    }

    private BiFunction<CharSequence, ConversionContext, Optional<Duration>> durationConverter() {
        return (object, context) -> {
            String value = object.toString().trim();
            if (value.startsWith("P")) {
                try {
                    return Optional.of(Duration.parse(value));
                } catch (DateTimeParseException e) {
                    context.reject(value, e);
                    return Optional.empty();
                }
            }
            int len = value.length();
            if (len >= 2) {
                int unitStart = len - 1;
                char last = value.charAt(unitStart);
                boolean trailingS = false;
                if (last == 's' && len >= 3) {
                    char prev = value.charAt(len - 2);
                    if (prev == 'm' || prev == 'n' || prev == 'u' || prev == 's' || prev == 'h' || prev == 'd') {
                        unitStart = len - 2;
                        last = prev;
                        trailingS = true;
                    }
                }
                if ((last == 'u' || last == 'n' || last == 's' || last == 'm' || last == 'h' || last == 'd')
                    && isSignedDigits(value, 0, unitStart)) {
                    try {
                        int amount = Integer.parseInt(value, 0, unitStart, 10);
                        switch (last) {
                            case 's' -> {
                                return Optional.of(Duration.ofSeconds(amount));
                            }
                            case 'm' -> {
                                return Optional.of(trailingS ? Duration.ofMillis(amount) : Duration.ofMinutes(amount));
                            }
                            case 'h' -> {
                                return Optional.of(Duration.ofHours(amount));
                            }
                            case 'd' -> {
                                return Optional.of(Duration.ofDays(amount));
                            }
                            case 'n' -> {
                                if (trailingS) {
                                    return Optional.of(Duration.ofNanos(amount));
                                }
                            }
                            case 'u' -> {
                                if (trailingS) {
                                    return Optional.of(Duration.ofNanos(amount * 1000L));
                                }
                            }
                            default -> {
                                // fall through to reject
                            }
                        }
                    } catch (NumberFormatException e) {
                        context.reject(value, e);
                        return Optional.empty();
                    }
                }
            }
            context.reject(
                value,
                new DateTimeParseException("Unparseable date format (" + value + "). Should either be a ISO-8601 duration or a round number followed by the unit type", value, 0)
            );
            return Optional.empty();
        };
    }

    private BiFunction<CharSequence, ConversionContext, Optional<Period>> periodConverter() {
        return (object, context) -> {
            String value = object.toString().trim();
            if (value.startsWith("P")) {
                try {
                    return Optional.of(Period.parse(value));
                } catch (DateTimeParseException e) {
                    context.reject(value, e);
                    return Optional.empty();
                }
            }
            int len = value.length();
            if (len >= 2) {
                int unitStart = len - 1;
                char last = value.charAt(unitStart);
                if (last == 's' && len >= 3) {
                    char prev = value.charAt(len - 2);
                    if (prev == 'u' || prev == 'n' || prev == 'y' || prev == 'w' || prev == 'm' || prev == 'M' || prev == 'd' || prev == 'D') {
                        unitStart = len - 2;
                        last = prev;
                    }
                }
                if ((last == 'y' || last == 'm' || last == 'M' || last == 'w' || last == 'd' || last == 'D' || last == 'u' || last == 'n')
                    && isSignedDigits(value, 0, unitStart)) {
                    try {
                        int amount = Integer.parseInt(value, 0, unitStart, 10);
                        switch (last) {
                            case 'y' -> {
                                return Optional.of(Period.ofYears(amount));
                            }
                            case 'm', 'M' -> {
                                return Optional.of(Period.ofMonths(amount));
                            }
                            case 'w' -> {
                                return Optional.of(Period.ofWeeks(amount));
                            }
                            case 'd', 'D' -> {
                                return Optional.of(Period.ofDays(amount));
                            }
                            default -> {
                                // fall through to reject
                            }
                        }
                    } catch (NumberFormatException e) {
                        context.reject(value, e);
                        return Optional.empty();
                    }
                }
            }
            context.reject(
                value,
                new DateTimeParseException("Unparseable date format (" + value + "). Should either be a ISO-8601 duration or a round number followed by the unit type", value, 0)
            );
            return Optional.empty();
        };
    }

    private static boolean isSignedDigits(String s, int start, int end) {
        if (start >= end) {
            return false;
        }
        int i = start;
        if (s.charAt(i) == '-') {
            i++;
            if (i >= end) {
                return false;
            }
        }
        for (; i < end; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private DateTimeFormatter getFormatter(String pattern, ConversionContext context) {
        var key = pattern + context.getLocale();
        var cachedFormatter = formattersCache.get(key);
        if (cachedFormatter != null) {
            return cachedFormatter;
        }
        var formatter = DateTimeFormatter.ofPattern(pattern, context.getLocale());
        formattersCache.put(key, formatter);

        return formatter;
    }

    private <T extends TemporalAccessor> void addTemporalToDateConverter(MutableConversionService conversionService, Class<T> temporalType, Function<T, Instant> toInstant) {
        conversionService.addConverter(temporalType, Date.class, (T object, Class<Date> targetType, ConversionContext context) -> Optional.of(Date.from(toInstant.apply(object))));
    }
}
