/*
 * Copyright Camunda Services GmbH and/or licensed to Camunda Services GmbH
 * under one or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information regarding copyright
 * ownership. Camunda licenses this file to you under the Apache License,
 * Version 2.0; you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.cibseven.bpm.engine.test.standalone.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import org.cibseven.bpm.engine.ProcessEngineException;
import org.cibseven.bpm.engine.impl.calendar.CycleBusinessCalendar;
import org.cibseven.bpm.engine.impl.calendar.DateTimeUtil;
import org.cibseven.bpm.engine.impl.util.ClockUtil;
import org.joda.time.DateTimeZone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

public class CycleBusinessCalendarTest {

  private static final String SPRING53 = "SPRING53";
  private static final String QUARTZ = "QUARTZ";

  // DateTimeUtil and Joda-Time keep the default time zone of their first use for the rest of the JVM.
  // Initialize them before the tests below switch it to Europe/Berlin: otherwise every later test of
  // the same surefire fork computes its dates in Berlin time.
  static {
    DateTimeUtil.now();
    DateTimeZone.getDefault();
  }

  public static Collection<Object[]> data() {
    return Arrays.asList(new Object[][] {
        { SPRING53, true },
        { SPRING53, false },
        { QUARTZ, true },
        { QUARTZ, false }
    });
  }

  @AfterEach
  public void tearDown() {
    ClockUtil.reset();
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testSimpleCron(String cronType, boolean supportLegacyQuartzSyntax) throws Exception {
    CycleBusinessCalendar businessCalendar = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);

    SimpleDateFormat simpleDateFormat = new SimpleDateFormat("yyyy MM dd - HH:mm");
    Date now = simpleDateFormat.parse("2011 03 11 - 17:23");
    ClockUtil.setCurrentTime(now);

    Date duedate = businessCalendar.resolveDuedate("0 0 0 1 * ?");

    Date expectedDuedate = simpleDateFormat.parse("2011 04 1 - 00:00");

    assertEquals(expectedDuedate, duedate);
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testSimpleDuration(String cronType, boolean supportLegacyQuartzSyntax) throws Exception {
    CycleBusinessCalendar businessCalendar = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);

    SimpleDateFormat simpleDateFormat = new SimpleDateFormat("yyyy MM dd - HH:mm");
    Date now = simpleDateFormat.parse("2010 06 11 - 17:23");
    ClockUtil.setCurrentTime(now);

    Date duedate = businessCalendar.resolveDuedate("R/P2DT5H70M");

    Date expectedDuedate = simpleDateFormat.parse("2010 06 13 - 23:33");

    assertEquals(expectedDuedate, duedate);
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testSimpleCronWithStartDate(String cronType, boolean supportLegacyQuartzSyntax) throws Exception {
    CycleBusinessCalendar businessCalendar = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);

    SimpleDateFormat simpleDateFormat = new SimpleDateFormat("yyyy MM dd - HH:mm");
    Date now = simpleDateFormat.parse("2011 03 11 - 17:23");

    Date duedate = businessCalendar.resolveDuedate("0 0 0 1 * ?", now);

    Date expectedDuedate = simpleDateFormat.parse("2011 04 1 - 00:00");

    assertEquals(expectedDuedate, duedate);
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testSimpleDurationWithStartDate(String cronType, boolean supportLegacyQuartzSyntax) throws Exception {
    CycleBusinessCalendar businessCalendar = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);

    SimpleDateFormat simpleDateFormat = new SimpleDateFormat("yyyy MM dd - HH:mm");
    Date now = simpleDateFormat.parse("2010 06 11 - 17:23");

    Date duedate = businessCalendar.resolveDuedate("R/P2DT5H70M", now);

    Date expectedDuedate = simpleDateFormat.parse("2010 06 13 - 23:33");

    assertEquals(expectedDuedate, duedate);
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testResolveDueDate(String cronType, boolean supportLegacyQuartzSyntax) throws Exception {
    CycleBusinessCalendar cbc = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);

    SimpleDateFormat sdf = new SimpleDateFormat("yyyy MM dd HH:mm");
    Date startDate = sdf.parse("2010 02 11 17:23");

    assertThat(sdf.format(cbc.resolveDuedate("0 0 * * * ?", startDate))).isEqualTo("2010 02 11 18:00");
    assertThat(sdf.format(cbc.resolveDuedate("*/10 * * * 2 ?", startDate))).isEqualTo("2010 02 11 17:23");
    assertThat(sdf.format(cbc.resolveDuedate("0 0 8-10 * * ?", startDate))).isEqualTo("2010 02 12 08:00");
    assertThat(sdf.format(cbc.resolveDuedate("0 0/30 8-10 * * ?", startDate))).isEqualTo("2010 02 12 08:00");
    assertThat(sdf.format(cbc.resolveDuedate("0 0 9-17 * * ?", startDate))).isEqualTo("2010 02 12 09:00");
    assertThat(sdf.format(cbc.resolveDuedate("0 0 0 25 12 ?", startDate))).isEqualTo("2010 12 25 00:00");
    assertThat(sdf.format(cbc.resolveDuedate("0 0 0 L 12 ?", startDate))).isEqualTo("2010 12 31 00:00");
    assertThat(sdf.format(cbc.resolveDuedate("0 0 * 1|2 * ?", startDate))).isEqualTo("2010 03 01 00:00");
    assertThat(sdf.format(cbc.resolveDuedate("0 0 6,19 * * ?", startDate))).isEqualTo("2010 02 11 19:00");
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testSpecialCharactersResolveDueDate(String cronType, boolean supportLegacyQuartzSyntax) throws Exception {
    CycleBusinessCalendar cbc = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);

    SimpleDateFormat sdf = new SimpleDateFormat("yyyy MM dd HH:mm");
    Date startDate = sdf.parse("2010 02 11 17:23");

    // Test special characters with appropriate syntax for each cron type
    assertThat(sdf.format(cbc.resolveDuedate(cronType.equals(SPRING53) ? "0 0 0 * * THUL" : "0 0 0 ? * 5L", startDate))).isEqualTo("2010 02 25 00:00");
    assertThat(sdf.format(cbc.resolveDuedate(cronType.equals(SPRING53) ? "0 0 0 1W * *" : "0 0 0 1W * ?", startDate))).isEqualTo("2010 03 01 00:00");
    assertThat(sdf.format(cbc.resolveDuedate(cronType.equals(SPRING53) ? "0 0 0 ? * 5#2" : "0 0 0 ? * 6#2", startDate))).isEqualTo("2010 02 12 00:00");
    
    boolean isSpring53 = cronType.equals(SPRING53);
    assertThat(sdf.format(cbc.resolveDuedate(isSpring53 ? "@monthly" : "0 0 0 1 * ?", startDate))).isEqualTo("2010 03 01 00:00");
    assertThat(sdf.format(cbc.resolveDuedate(isSpring53 ? "@annually" : "0 0 0 1 1 ?", startDate))).isEqualTo("2011 01 01 00:00");
    assertThat(sdf.format(cbc.resolveDuedate(isSpring53 ? "@yearly" : "0 0 0 1 1 ?", startDate))).isEqualTo("2011 01 01 00:00");
    assertThat(sdf.format(cbc.resolveDuedate(isSpring53 ? "@weekly" : "0 0 0 ? * SUN", startDate))).isEqualTo("2010 02 14 00:00");
    assertThat(sdf.format(cbc.resolveDuedate(isSpring53 ? "@daily" : "0 0 0 * * ?", startDate))).isEqualTo("2010 02 12 00:00");
    assertThat(sdf.format(cbc.resolveDuedate(isSpring53 ? "@midnight" : "0 0 0 * * ?", startDate))).isEqualTo("2010 02 12 00:00");
    assertThat(sdf.format(cbc.resolveDuedate(isSpring53 ? "@hourly" : "0 0 * * * ?", startDate))).isEqualTo("2010 02 11 18:00");
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testEndOfMonthRelativeExpressions(String cronType, boolean supportLegacyQuartzSyntax) throws ParseException {
    SimpleDateFormat sdf = new SimpleDateFormat("yyyy MM dd HH:mm");
    CycleBusinessCalendar cbc = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);

    Date startDate = sdf.parse("2025 02 14 12:00");

    // All of these assertions should pass
    assertThat(sdf.format(cbc.resolveDuedate("0 37 14 L-22 * ?", startDate))).isEqualTo("2025 03 09 14:37");
    assertThat(sdf.format(cbc.resolveDuedate("0 23 8 L-2 * ?", startDate))).isEqualTo("2025 02 26 08:23");
    assertThat(sdf.format(cbc.resolveDuedate("0 37 8 L-1 * ?", startDate))).isEqualTo("2025 02 27 08:37");
    assertThat(sdf.format(cbc.resolveDuedate("0 0 12 L-15 * ?", startDate))).isEqualTo("2025 03 16 12:00");
    assertThat(sdf.format(cbc.resolveDuedate("0 0 12 L-27 * ?", startDate))).isEqualTo("2025 03 04 12:00");

    // leap year
    startDate = sdf.parse("2000 02 26 10:00");
    assertThat(sdf.format(cbc.resolveDuedate("0 15 10 L-3 2 ?", startDate))).isEqualTo("2000 02 26 10:15");
    startDate = sdf.parse("2000 02 27 10:00");
    assertThat(sdf.format(cbc.resolveDuedate("0 15 10 L-3 2 ?", startDate))).isEqualTo("2001 02 25 10:15");
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testTooManyArgumentExpressions(String cronType, boolean supportLegacyQuartzSyntax) throws ParseException {
    SimpleDateFormat sdf = new SimpleDateFormat("yyyy MM dd HH:mm");
    CycleBusinessCalendar cbc = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);

    Date startDate = sdf.parse("2025 02 14 12:00");

    assertThatThrownBy(() -> cbc.resolveDuedate("0 15 10 * * ? 2025 *", startDate))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Exception while parsing cycle expression");
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testLegacyCronPatching(String cronType, boolean supportLegacyQuartzSyntax) throws Exception {
    // Only run this test for QUARTZ with legacy support enabled
    if (cronType.equals(QUARTZ) && supportLegacyQuartzSyntax) {
      CycleBusinessCalendar cbc = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);
      SimpleDateFormat sdf = new SimpleDateFormat("yyyy MM dd HH:mm");
      Date startDate = sdf.parse("2010 02 11 17:23");

      // Both day-of-month and day-of-week fields are set, which is not allowed in Quartz; day-of-month must be replaced with '?'
      // "0 0 0 1 * 2" -> "0 0 0 ? * 2"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 1 * 2", startDate))).isEqualTo("2010 02 15 00:00");

      // If the day-of-month uses the weekday modifier (W), the day-of-week field must be cleared (set to '?')
      // "0 0 0 1W * 2" -> "0 0 0 1W * ?"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 1W * 2", startDate))).isEqualTo("2010 03 01 00:00");

      // If the day-of-week uses the last day modifier (L), the day-of-month field must be cleared (set to '?')
      // "0 0 0 1 * 5L" (5L = last Thursday of month) -> "0 0 0 ? * 5L"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 1 * 5L", startDate))).isEqualTo("2010 02 25 00:00");

      // If the day-of-week uses the Nth occurrence modifier (#), the day-of-month field must be cleared (set to '?')
      // "0 0 0 1 * 6#2" -> "0 0 0 ? * 6#2"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 1 * 6#2", startDate))).isEqualTo("2010 02 12 00:00");

      // When day-of-month is a wildcard ('*') and day-of-week uses the last day modifier (L), day-of-month must be set to '?'
      // "0 0 0 * * 5L" -> "0 0 0 ? * 5L"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 * * 5L", startDate))).isEqualTo("2010 02 25 00:00");

      // If the day-of-month uses the weekday modifier (W) and day-of-week is a wildcard ('*'), day-of-week must be set to '?'
      // "0 0 0 1W * *" -> "0 0 0 1W * ?"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 1W * *", startDate))).isEqualTo("2010 03 01 00:00");

      // Both day-of-month and day-of-week fields are '*' (ambiguous scheduling)
      // "0 0 0 * * *" -> "0 0 0 * * ?"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 * * *", startDate))).isEqualTo("2010 02 12 00:00");

      // Both day-of-month and day-of-week fields are '?' (no scheduling criteria)
      // "0 0 0 ? * ?" -> "0 0 0 ? * *"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 ? * ?", startDate))).isEqualTo("2010 02 12 00:00");

      // Increments beyond the range of the field match the start value only, the increment is removed
      // "0 0/60 * * * ?" -> "0 0 * * * ?"
      assertThat(sdf.format(cbc.resolveDuedate("0 0/60 * * * ?", startDate))).isEqualTo("2010 02 11 18:00");
      // "0 0/120 * * * ?" -> "0 0 * * * ?" (hourly, not every two hours)
      assertThat(sdf.format(cbc.resolveDuedate("0 0/120 * * * ?", startDate))).isEqualTo("2010 02 11 18:00");
      // "0 5/60 * * * ?" -> "0 5 * * * ?"
      assertThat(sdf.format(cbc.resolveDuedate("0 5/60 * * * ?", startDate))).isEqualTo("2010 02 11 18:05");
      // "0/60 0 0 * * ?" -> "0 0 0 * * ?"
      assertThat(sdf.format(cbc.resolveDuedate("0/60 0 0 * * ?", startDate))).isEqualTo("2010 02 12 00:00");
      // "0 0 0/24 * * ?" -> "0 0 0 * * ?"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0/24 * * ?", startDate))).isEqualTo("2010 02 12 00:00");
      // "0 0 0 1/32 * ?" -> "0 0 0 1 * ?"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 1/32 * ?", startDate))).isEqualTo("2010 03 01 00:00");
      // "0 0 0 1 1/13 ?" -> "0 0 0 1 1 ?"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 1 1/13 ?", startDate))).isEqualTo("2011 01 01 00:00");
      // "0 0 0 ? * 1/8" -> "0 0 0 ? * 1" (Sunday)
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 ? * 1/8", startDate))).isEqualTo("2010 02 14 00:00");
      // increments within the range of the field are kept: minutes 0 and 59
      assertThat(sdf.format(cbc.resolveDuedate("0 0/59 * * * ?", startDate))).isEqualTo("2010 02 11 17:59");
      // a range with an out-of-range increment becomes its start value
      // "0 0-30/60 * * * ?" -> "0 0 * * * ?"
      assertThat(sdf.format(cbc.resolveDuedate("0 0-30/60 * * * ?", startDate))).isEqualTo("2010 02 11 18:00");
      // each element of a list is patched: "0 0/60,30 * * * ?" -> "0 0,30 * * * ?"
      assertThat(sdf.format(cbc.resolveDuedate("0 0/60,30 * * * ?", startDate))).isEqualTo("2010 02 11 17:30");
      // day names: "0 0 0 ? * MON/8" -> "0 0 0 ? * MON"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 ? * MON/8", startDate))).isEqualTo("2010 02 15 00:00");
      // a range of names keeps the whole range, only the step is removed
      // "0 0 0 ? * MON-FRI/8" -> "0 0 0 ? * MON-FRI" (every weekday, not Mondays only)
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 ? * MON-FRI/8", startDate))).isEqualTo("2010 02 12 00:00");
      // "0 0 0 ? * MON-WED/8" -> "0 0 0 ? * MON-WED"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 ? * MON-WED/8", startDate))).isEqualTo("2010 02 15 00:00");
      // "0 0 0 1 JAN-MAR/13 ?" -> "0 0 0 1 JAN-MAR ?"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 1 JAN-MAR/13 ?", startDate))).isEqualTo("2010 03 01 00:00");
      // year field: "0 0 0 1 1 ? 2027/3000" -> "0 0 0 1 1 ? 2027"
      assertThat(sdf.format(cbc.resolveDuedate("0 0 0 1 1 ? 2027/3000", startDate))).isEqualTo("2027 01 01 00:00");
      // tabs and repeated spaces between the fields
      assertThat(sdf.format(cbc.resolveDuedate("0\t0/60  *  *\t* ?", startDate))).isEqualTo("2010 02 11 18:00");
      assertThat(sdf.format(cbc.resolveDuedate("0  0  0  1  *  MON", startDate))).isEqualTo("2010 02 15 00:00");
      // '*/60' was rejected by Quartz 1.8.4 as well
      assertThatThrownBy(() -> cbc.resolveDuedate("0 */60 * * * ?", startDate))
          .isInstanceOf(ProcessEngineException.class)
          .hasMessageContaining("Exception while parsing cycle expression");
    }
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testLegacyCronPatchingDisabled(String cronType, boolean supportLegacyQuartzSyntax) throws Exception {
    // Only run this test for QUARTZ with legacy support DISABLED
    if (cronType.equals(QUARTZ) && !supportLegacyQuartzSyntax) {
      CycleBusinessCalendar cbc = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);
      SimpleDateFormat sdf = new SimpleDateFormat("yyyy MM dd HH:mm");
      Date startDate = sdf.parse("2010 02 11 17:23");

      // Legacy expressions should fail, when supportLegacyQuartzSyntax is false

      // Both day-of-month (1) and day-of-week (2) are set - should fail
      assertThatThrownBy(() -> cbc.resolveDuedate("0 0 0 1 * 2", startDate))
          .isInstanceOf(ProcessEngineException.class)
          .hasMessageContaining("Exception while parsing cycle expression");

      // day-of-month has 'W' but day-of-week is also set - should fail
      assertThatThrownBy(() -> cbc.resolveDuedate("0 0 0 1W * 2", startDate))
          .isInstanceOf(ProcessEngineException.class)
          .hasMessageContaining("Exception while parsing cycle expression");

      // day-of-month is set and day-of-week has 'L' - should fail
      assertThatThrownBy(() -> cbc.resolveDuedate("0 0 0 1 * 5L", startDate))
          .isInstanceOf(ProcessEngineException.class)
          .hasMessageContaining("Exception while parsing cycle expression");

      // day-of-month is set and day-of-week has '#' - should fail
      assertThatThrownBy(() -> cbc.resolveDuedate("0 0 0 1 * 6#2", startDate))
          .isInstanceOf(ProcessEngineException.class)
          .hasMessageContaining("Exception while parsing cycle expression");

      // day-of-month is '*', day-of-week is 5L - should fail (both are set, not using ?)
      assertThatThrownBy(() -> cbc.resolveDuedate("0 0 0 * * 5L", startDate))
          .isInstanceOf(ProcessEngineException.class)
          .hasMessageContaining("Exception while parsing cycle expression");

      // day-of-month is 1W, day-of-week is '*' - should fail (both are set, not using ?)
      assertThatThrownBy(() -> cbc.resolveDuedate("0 0 0 1W * *", startDate))
          .isInstanceOf(ProcessEngineException.class)
          .hasMessageContaining("Exception while parsing cycle expression");

      // Both day-of-month and day-of-week fields are '*' - should fail
      assertThatThrownBy(() -> cbc.resolveDuedate("0 0 0 * * *", startDate))
          .isInstanceOf(ProcessEngineException.class)
          .hasMessageContaining("Exception while parsing cycle expression");

      // Both day-of-month and day-of-week fields are '?' - should fail
      assertThatThrownBy(() -> cbc.resolveDuedate("0 0 0 ? * ?", startDate))
          .isInstanceOf(ProcessEngineException.class)
          .hasMessageContaining("Exception while parsing cycle expression");

      // Increment beyond the range of the field - should fail
      assertThatThrownBy(() -> cbc.resolveDuedate("0 0/60 * * * ?", startDate))
          .isInstanceOf(ProcessEngineException.class)
          .hasMessageContaining("Exception while parsing cycle expression");
    }
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testSevenFieldCronExpression(String cronType, boolean supportLegacyQuartzSyntax) throws Exception {
    CycleBusinessCalendar cbc = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);
    SimpleDateFormat sdf = new SimpleDateFormat("yyyy MM dd HH:mm");
    Date startDate = sdf.parse("2025 02 14 12:00");

    // 7-field cron expression: "0 0 12 15 2 ? 2025"
    if (cronType.equals(QUARTZ)) {
      // Should work for QUARTZ: 15th Feb 2025 at 12:00
      assertThat(sdf.format(cbc.resolveDuedate("0 0 12 15 2 ? 2025", startDate))).isEqualTo("2025 02 15 12:00");
    } else if (cronType.equals(SPRING53)) {
      // Should throw for SPRING53: 7 fields not supported
      assertThatThrownBy(() -> cbc.resolveDuedate("0 0 12 15 2 ? 2025", startDate))
          .isInstanceOf(ProcessEngineException.class)
          .hasMessageContaining("Exception while parsing cycle expression");
    }
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testCronSkipsRepeatedHourWhenClocksGoBack(String cronType, boolean supportLegacyQuartzSyntax) throws Exception {
    TimeZone defaultTimeZone = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
      CycleBusinessCalendar cbc = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);
      SimpleDateFormat sdf = new SimpleDateFormat("yyyy MM dd HH:mm z", Locale.ENGLISH);

      // 25.10.2026: clocks go back from 03:00 CEST to 02:00 CET
      assertThat(sdf.format(cbc.resolveDuedate("0 0/15 * * * ?", sdf.parse("2026 10 25 02:30 CEST")))).isEqualTo("2026 10 25 02:45 CEST");
      assertThat(sdf.format(cbc.resolveDuedate("0 0/15 * * * ?", sdf.parse("2026 10 25 02:45 CEST")))).isEqualTo("2026 10 25 03:00 CET");
      assertThat(sdf.format(cbc.resolveDuedate("0 0/5 * * * ?", sdf.parse("2026 10 25 02:55 CEST")))).isEqualTo("2026 10 25 03:00 CET");
      assertThat(sdf.format(cbc.resolveDuedate("0 0/6 * * * ?", sdf.parse("2026 10 25 02:54 CEST")))).isEqualTo("2026 10 25 03:00 CET");
      assertThat(sdf.format(cbc.resolveDuedate("0 0 * * * ?", sdf.parse("2026 10 25 02:00 CEST")))).isEqualTo("2026 10 25 03:00 CET");
      assertThat(sdf.format(cbc.resolveDuedate("0 0 1-3 * * ?", sdf.parse("2026 10 25 02:00 CEST")))).isEqualTo("2026 10 25 03:00 CET");
      // a timer created within the repeated hour fires after it
      assertThat(sdf.format(cbc.resolveDuedate("0 0/15 * * * ?", sdf.parse("2026 10 25 02:10 CET")))).isEqualTo("2026 10 25 03:00 CET");
      // a daily timer within the repeated hour fires once
      assertThat(sdf.format(cbc.resolveDuedate("0 0 2 * * ?", sdf.parse("2026 10 25 01:00 CEST")))).isEqualTo("2026 10 25 02:00 CEST");
      assertThat(sdf.format(cbc.resolveDuedate("0 0 2 * * ?", sdf.parse("2026 10 25 02:00 CEST")))).isEqualTo("2026 10 26 02:00 CET");
      // a daily timer outside the repeated hour is not affected
      assertThat(sdf.format(cbc.resolveDuedate("0 0 3 * * ?", sdf.parse("2026 10 25 02:00 CEST")))).isEqualTo("2026 10 25 03:00 CET");
      // spring forward is not affected
      assertThat(sdf.format(cbc.resolveDuedate("0 0/15 * * * ?", sdf.parse("2026 03 29 01:45 CET")))).isEqualTo("2026 03 29 03:00 CEST");
    } finally {
      TimeZone.setDefault(defaultTimeZone);
    }
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testIsoCycleSkipsRepeatedHourWhenClocksGoBack(String cronType, boolean supportLegacyQuartzSyntax) throws Exception {
    TimeZone defaultTimeZone = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
      CycleBusinessCalendar cbc = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);
      SimpleDateFormat sdf = new SimpleDateFormat("yyyy MM dd HH:mm z", Locale.ENGLISH);

      // 25.10.2026: clocks go back from 03:00 CEST to 02:00 CET
      assertThat(sdf.format(cbc.resolveDuedate("R/PT15M", sdf.parse("2026 10 25 02:30 CEST")))).isEqualTo("2026 10 25 02:45 CEST");
      assertThat(sdf.format(cbc.resolveDuedate("R/PT15M", sdf.parse("2026 10 25 02:45 CEST")))).isEqualTo("2026 10 25 03:00 CET");
      assertThat(sdf.format(cbc.resolveDuedate("R/PT1H", sdf.parse("2026 10 25 02:00 CEST")))).isEqualTo("2026 10 25 03:00 CET");
      // the interval grid is kept: 02:55 CEST + n * 10 minutes
      assertThat(sdf.format(cbc.resolveDuedate("R/PT10M", sdf.parse("2026 10 25 02:55 CEST")))).isEqualTo("2026 10 25 03:05 CET");
      // skipped repetitions of a limited cycle are not counted: 03:00 CET is the first of the 3 repetitions
      assertThat(sdf.format(cbc.resolveDuedate("R3/PT15M", sdf.parse("2026 10 25 02:45 CEST")))).isEqualTo("2026 10 25 03:00 CET");
      // a daily cycle adds a calendar day and stays in the first pass
      assertThat(sdf.format(cbc.resolveDuedate("R/P1D", sdf.parse("2026 10 24 02:30 CEST")))).isEqualTo("2026 10 25 02:30 CEST");
      // a cycle with an end date and no start date is calculated backwards from the end date
      assertThat(sdf.format(cbc.resolveDuedate("R/PT15M/2026-12-31T00:00:00+01:00", sdf.parse("2026 10 25 02:30 CEST")))).isEqualTo("2026 10 25 02:45 CEST");
      assertThat(sdf.format(cbc.resolveDuedate("R/PT15M/2026-12-31T00:00:00+01:00", sdf.parse("2026 10 25 02:45 CEST")))).isEqualTo("2026 10 25 03:00 CET");
      assertThat(sdf.format(cbc.resolveDuedate("R/PT1H/2026-12-31T00:00:00+01:00", sdf.parse("2026 10 25 02:00 CEST")))).isEqualTo("2026 10 25 03:00 CET");
      // the 3 repetitions before the end date 03:15 CET are 02:30 CEST, 02:45 CEST and 03:00 CET, the skipped ones are not counted
      assertThat(sdf.format(cbc.resolveDuedate("R3/PT15M/2026-10-25T03:15:00+01:00", sdf.parse("2026 10 25 02:20 CEST")))).isEqualTo("2026 10 25 02:30 CEST");
      // spring forward is not affected
      assertThat(sdf.format(cbc.resolveDuedate("R/PT15M", sdf.parse("2026 03 29 01:45 CET")))).isEqualTo("2026 03 29 03:00 CEST");
      assertThat(sdf.format(cbc.resolveDuedate("R/PT15M/2026-12-31T00:00:00+01:00", sdf.parse("2026 03 29 01:45 CET")))).isEqualTo("2026 03 29 03:00 CEST");
    } finally {
      TimeZone.setDefault(defaultTimeZone);
    }
  }

  @ParameterizedTest
  @MethodSource("data")
  public void testCycleDoesNotLoopWhenDueDateIsComparedAsLocalTime(String cronType, boolean supportLegacyQuartzSyntax) throws Exception {
    TimeZone defaultTimeZone = TimeZone.getDefault();
    try {
      ZoneId zone = ZoneId.of("Europe/Berlin");
      TimeZone.setDefault(TimeZone.getTimeZone(zone));
      CycleBusinessCalendar cbc = new CycleBusinessCalendar(cronType, supportLegacyQuartzSyntax);
      SimpleDateFormat sdf = new SimpleDateFormat("yyyy MM dd HH:mm z", Locale.ENGLISH);

      // the repeated hour 02:00-02:59 CET is skipped
      // cron and ISO 8601 cycles; the ISO cycles carry their start date like a created timer (see TimerEntity#replaceRepeatCycleAndDate)
      // or an end date, which is kept as it is and the due dates are calculated backwards from it
      for (String cycle : Arrays.asList("0 0/15 * * * ?", "R/2026-10-25T02:00:00+02:00/PT15M", "R/PT15M/2026-12-31T00:00:00+01:00")) {
        assertThat(simulateJobExecutor(cbc, cycle, zone, sdf)).as(cycle).containsExactly(
            "2026 10 25 02:15 CEST",
            "2026 10 25 02:30 CEST",
            "2026 10 25 02:45 CEST",
            "2026 10 25 03:00 CET",
            "2026 10 25 03:15 CET");
      }

      // a limited cycle fires at its start and then 3 times, the skipped repetitions are not counted
      String limitedCycle = "R3/2026-10-25T02:30:00+02:00/PT15M";
      assertThat(simulateJobExecutor(cbc, limitedCycle, zone, sdf)).as(limitedCycle).containsExactly(
          "2026 10 25 02:30 CEST",
          "2026 10 25 02:45 CEST",
          "2026 10 25 03:00 CET",
          "2026 10 25 03:15 CET");

      // a limited cycle with an end date fires 3 times before the end date and at the end date
      String limitedCycleWithEndDate = "R3/PT15M/2026-10-25T03:15:00+01:00";
      assertThat(simulateJobExecutor(cbc, limitedCycleWithEndDate, zone, sdf)).as(limitedCycleWithEndDate).containsExactly(
          "2026 10 25 02:30 CEST",
          "2026 10 25 02:45 CEST",
          "2026 10 25 03:00 CET",
          "2026 10 25 03:15 CET");
    } finally {
      TimeZone.setDefault(defaultTimeZone);
    }
  }

  /**
   * Simulates the job executor from 02:00 CEST to 03:20 CET: the due date is persisted as local time without
   * offset, a job is acquired when "due date <= now" holds for the local times and the next due date is
   * calculated from the current time (see TimerEntity#calculateNewDueDate).
   *
   * @return the times at which the timer fired
   */
  protected List<String> simulateJobExecutor(CycleBusinessCalendar cbc, String cycle, ZoneId zone, SimpleDateFormat sdf) {
    Instant start = Instant.parse("2026-10-25T00:00:00Z"); // 02:00 CEST, clocks go back at 01:00Z
    Instant end = Instant.parse("2026-10-25T02:20:00Z");   // 03:20 CET

    ClockUtil.setCurrentTime(Date.from(start));
    Date dueDate = cbc.resolveDuedate(cycle);

    List<String> executions = new ArrayList<>();
    for (Instant now = start; dueDate != null && now.isBefore(end); now = now.plusSeconds(1)) {
      if (!toLocalDateTime(dueDate, zone).isAfter(LocalDateTime.ofInstant(now, zone))) {
        executions.add(sdf.format(Date.from(now)));
        // the job is executed shortly after it has been acquired
        ClockUtil.setCurrentTime(Date.from(now.plusMillis(1)));
        // null when a limited cycle has no repetitions left
        dueDate = cbc.resolveDuedate(cycle);
      }
    }
    return executions;
  }

  protected LocalDateTime toLocalDateTime(Date date, ZoneId zone) {
    return LocalDateTime.ofInstant(date.toInstant(), zone);
  }

}
