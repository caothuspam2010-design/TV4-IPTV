package com.tv44.iptv.epg;

import org.junit.Test;

import java.util.Calendar;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class EpgRepositoryTest {

    @Test
    public void parseXmltvTimestamp_parsesOffsetAndProgressCorrectly() {
        long start = EpgRepository.parseXmltvTimestamp("20261217190000 +0700");
        long stop = EpgRepository.parseXmltvTimestamp("20261217200000 +0700");

        Calendar expectedUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        expectedUtc.clear();
        expectedUtc.set(2026, Calendar.DECEMBER, 17, 12, 0, 0);

        assertEquals(expectedUtc.getTimeInMillis(), start);
        assertEquals(3600_000L, stop - start);

        EpgRepository.EpgProgram prog = new EpgRepository.EpgProgram("Thời sự", "", start, stop);
        EpgRepository.NowNext nn = new EpgRepository.NowNext(prog, null);
        assertEquals(50, nn.getProgressPercent(start + 1800_000L));
        assertTrue(EpgRepository.parseXmltvTimestamp("bad") < 0);
    }
}
