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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import org.cibseven.bpm.engine.impl.calendar.DateTimeUtil;
import org.cibseven.bpm.engine.impl.calendar.DurationHelper;
import org.cibseven.bpm.engine.impl.util.ClockUtil;
import org.joda.time.DateTimeZone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

public class DurationHelperTest {

  // DateTimeUtil and Joda-Time keep the default time zone of their first use for the rest of the JVM.
  // Initialize them before the tests below switch it to Europe/Berlin: otherwise every later test of
  // the same surefire fork computes its dates in Berlin time.
  static {
    DateTimeUtil.now();
    DateTimeZone.getDefault();
  }

  @AfterEach
  public void tearDown() {
    ClockUtil.reset();
  }
  
  @Test
  public void shouldNotExceedNumber() throws Exception {
    ClockUtil.setCurrentTime(new Date(0));
    DurationHelper dh = new DurationHelper("R2/PT10S");

    ClockUtil.setCurrentTime(new Date(15000));
    assertEquals(20000, dh.getDateAfter().getTime());


    ClockUtil.setCurrentTime(new Date(30000));
    assertNull(dh.getDateAfter());
  }

  @Test
  public void shouldNotExceedNumberPeriods() throws Exception {
    ClockUtil.setCurrentTime(parse("19700101-00:00:00"));
    DurationHelper dh = new DurationHelper("R2/1970-01-01T00:00:00/1970-01-01T00:00:10");

    ClockUtil.setCurrentTime(parse("19700101-00:00:15"));
    assertEquals(parse("19700101-00:00:20"), dh.getDateAfter());


    ClockUtil.setCurrentTime(parse("19700101-00:00:30"));
    assertNull(dh.getDateAfter());
  }

  @Test
  public void shouldNotExceedNumberNegative() throws Exception {
    ClockUtil.setCurrentTime(parse("19700101-00:00:00"));
    DurationHelper dh = new DurationHelper("R2/PT10S/1970-01-01T00:00:50");

    ClockUtil.setCurrentTime(parse("19700101-00:00:20"));
    assertEquals(parse("19700101-00:00:30"), dh.getDateAfter());


    ClockUtil.setCurrentTime(parse("19700101-00:00:35"));

    assertEquals(parse("19700101-00:00:40"), dh.getDateAfter());
  }
  
  @Test
  public void shouldNotExceedNumberWithStartDate() throws Exception {
    DurationHelper dh = new DurationHelper("R2/PT10S", new Date(0));
    assertEquals(20000, dh.getDateAfter(new Date(15000)).getTime());
    assertNull(dh.getDateAfter(new Date(30000)));
  }

  @Test
  public void shouldNotExceedNumberPeriodsWithStartDate() throws Exception {
    DurationHelper dh = new DurationHelper("R2/1970-01-01T00:00:00/1970-01-01T00:00:10", parse("19700101-00:00:00"));

    assertEquals(parse("19700101-00:00:20"), dh.getDateAfter(parse("19700101-00:00:15")));
    assertNull(dh.getDateAfter(parse("19700101-00:00:30")));
  }

  @Test
  public void shouldNotExceedNumberNegativeWithStartDate() throws Exception {
    DurationHelper dh = new DurationHelper("R2/PT10S/1970-01-01T00:00:50", parse("19700101-00:00:00"));

    assertEquals(parse("19700101-00:00:30"), dh.getDateAfter(parse("19700101-00:00:20")));

    assertEquals(parse("19700101-00:00:40"), dh.getDateAfter(parse("19700101-00:00:35")));
  }
  
  @Test
  public void shouldParseAllSupportedISO8601DurationPatterns() throws Exception {
    // given
    // when
    DurationHelper PnYnMnDTnHnMnS = new DurationHelper("P1Y5M21DT19H47M55S", parse("19700101-00:00:00"));
    DurationHelper PnW = new DurationHelper("P2W", parse("19700101-00:00:00"));
    // then
    assertThat(PnYnMnDTnHnMnS.getDateAfter()).isEqualTo(parse("19710622-19:47:55"));
    assertThat(PnW.getDateAfter()).isEqualTo(parse("19700115-00:00:00"));
  }

  @Test
  public void shouldParseP4W() throws Exception {
    // given

    // when
    DurationHelper PnW = new DurationHelper("P4W", parse("19700101-00:00:00"));

    // then
    assertThat(PnW.getDateAfter()).isEqualTo(parse("19700129-00:00:00"));
  }

  @Test
  public void shouldParseP5W() throws Exception {
    // given

    // when
    DurationHelper PnW = new DurationHelper("P5W", parse("19700101-00:00:00"));

    // then
    assertThat(PnW.getDateAfter()).isEqualTo(parse("19700205-00:00:00"));
  }

  @Test
  public void shouldParseP22W() throws Exception {
    // given

    // when
    DurationHelper PnW = new DurationHelper("P22W", parse("19700101-00:00:00"));

    // then
    assertThat(PnW.getDateAfter()).isEqualTo(parse("19700604-00:00:00"));
  }

  @Test
  public void shouldNotSkipRepeatedHourByDefault() throws Exception {
    TimeZone defaultTimeZone = TimeZone.getDefault();
    try {
      // 25.10.2026: clocks go back from 03:00 CEST to 02:00 CET
      TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
      Date start = parseWithZone("2026 10 25 02:45 CEST");
      DurationHelper dh = new DurationHelper("R3/PT15M", start);

      assertThat(dh.getDateAfter(start)).isEqualTo(parseWithZone("2026 10 25 02:00 CET"));
    } finally {
      TimeZone.setDefault(defaultTimeZone);
    }
  }

  @Test
  public void shouldSkipRepeatedHourWithoutCountingSkippedRepetitions() throws Exception {
    TimeZone defaultTimeZone = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
      Date start = parseWithZone("2026 10 25 02:45 CEST");
      DurationHelper dh = new DurationHelper("R3/PT15M", start);
      dh.setSkipRepeatedHour(true);

      // 02:00, 02:15, 02:30 and 02:45 CET are skipped, the 3 repetitions follow
      assertThat(dh.getDateAfter(start)).isEqualTo(parseWithZone("2026 10 25 03:00 CET"));
      assertThat(dh.getDateAfter(parseWithZone("2026 10 25 03:00 CET"))).isEqualTo(parseWithZone("2026 10 25 03:15 CET"));
      assertThat(dh.getDateAfter(parseWithZone("2026 10 25 03:15 CET"))).isEqualTo(parseWithZone("2026 10 25 03:30 CET"));
      // 03:31, not 03:30: getDateAfter returns the last repetition itself when called exactly at it, regardless of
      // the repeated hour; the job executor calls it after the due date, so any later time shows that none is left
      assertThat(dh.getDateAfter(parseWithZone("2026 10 25 03:31 CET"))).isNull();
    } finally {
      TimeZone.setDefault(defaultTimeZone);
    }
  }

  @Test
  public void shouldSkipRepeatedHourOfDueDateWithRepeatOffset() throws Exception {
    TimeZone defaultTimeZone = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
      DurationHelper dh = new DurationHelper("R/PT15M", parseWithZone("2026 10 25 02:00 CEST"));
      dh.setRepeatOffset(30 * 60 * 1000);
      dh.setSkipRepeatedHour(true);

      // the grid point 02:30 CEST is in the first pass, but its due date 02:00 CET (with the offset) is skipped
      assertThat(dh.getDateAfter(parseWithZone("2026 10 25 02:45 CEST"))).isEqualTo(parseWithZone("2026 10 25 03:00 CET"));
    } finally {
      TimeZone.setDefault(defaultTimeZone);
    }
  }

  @Test
  public void shouldNotSkipRepeatedHourByDefaultWithEndDate() throws Exception {
    TimeZone defaultTimeZone = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
      DurationHelper dh = new DurationHelper("R/PT15M/2026-12-31T00:00:00+01:00");

      assertThat(dh.getDateAfter(parseWithZone("2026 10 25 02:45 CEST"))).isEqualTo(parseWithZone("2026 10 25 02:00 CET"));
    } finally {
      TimeZone.setDefault(defaultTimeZone);
    }
  }

  @Test
  public void shouldSkipRepeatedHourWithEndDateWithoutCountingSkippedRepetitions() throws Exception {
    TimeZone defaultTimeZone = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
      DurationHelper dh = new DurationHelper("R3/PT15M/2026-10-25T03:15:00+01:00");
      dh.setSkipRepeatedHour(true);

      // counted backwards from the end date 03:15 CET: 03:00 CET, then 02:00-02:45 CET are skipped, 02:45 and 02:30 CEST
      assertThat(dh.getDateAfter(parseWithZone("2026 10 25 02:20 CEST"))).isEqualTo(parseWithZone("2026 10 25 02:30 CEST"));
      assertThat(dh.getDateAfter(parseWithZone("2026 10 25 02:30 CEST"))).isEqualTo(parseWithZone("2026 10 25 02:45 CEST"));
      assertThat(dh.getDateAfter(parseWithZone("2026 10 25 02:45 CEST"))).isEqualTo(parseWithZone("2026 10 25 03:00 CET"));
      assertThat(dh.getDateAfter(parseWithZone("2026 10 25 03:00 CET"))).isEqualTo(parseWithZone("2026 10 25 03:15 CET"));
      // 03:16, not 03:15: getDateAfter returns the end date itself when called exactly at it
      assertThat(dh.getDateAfter(parseWithZone("2026 10 25 03:16 CET"))).isNull();
    } finally {
      TimeZone.setDefault(defaultTimeZone);
    }
  }

  @Test
  public void shouldSkipEndDateInRepeatedHour() throws Exception {
    TimeZone defaultTimeZone = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
      DurationHelper dh = new DurationHelper("R/PT15M/2026-10-25T02:30:00+01:00");
      dh.setSkipRepeatedHour(true);

      // the remaining repetitions 02:00-02:30 CET, including the end date, are all in the second pass
      assertThat(dh.getDateAfter(parseWithZone("2026 10 25 02:50 CEST"))).isNull();
    } finally {
      TimeZone.setDefault(defaultTimeZone);
    }
  }

  private Date parseWithZone(String str) throws Exception {
    return new SimpleDateFormat("yyyy MM dd HH:mm z", Locale.ENGLISH).parse(str);
  }

  private Date parse(String str) throws Exception {
    SimpleDateFormat simpleDateFormat = new SimpleDateFormat("yyyyMMdd-HH:mm:ss");
    return simpleDateFormat.parse(str);
  }


}