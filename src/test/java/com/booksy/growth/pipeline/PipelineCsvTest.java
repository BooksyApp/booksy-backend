package com.booksy.growth.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

class PipelineCsvTest {

    // Trimmed from brand/outreach/targets-2026-12-04/targets.csv: quoted multi-line cell, commas, doubled quotes, CRLF.
    private static final String SAMPLE = "rank,tier,name,district_baku,instagram,followers_approx,public_business_contact,why_good_fit,first_message_az,status\r\n"
            + "1,A,ELUX Barbershop,Nəsimi,@elux.barbershop,1.4K,+994 70 807 70 78,\"Kiçik müstəqil bərbər, 10:00–21:00 açıq\","
            + "\"Salam! Səhifənizdə \"\"qrafik\"\" gördük.\nYazılışı özünüz düzürsünüz?\",replaced with v2 2026-12-03 17:26\r\n"
            + "2,A,Second Salon,Yasamal,https://www.instagram.com/Second.Salon/?hl=az,22.2K,info@second.az / +994 50 859 90 97 (bio WhatsApp),why,msg,sent 2026-12-03 19:42\r\n"
            + "3,B,Third,Binəqədi,,,,,,\r\n";

    @Test
    void parsesQuotedMultilineCells() {
        List<List<String>> rows = PipelineCsv.parse(SAMPLE);
        assertEquals(4, rows.size());
        assertEquals(10, rows.get(1).size());
        assertEquals("Kiçik müstəqil bərbər, 10:00–21:00 açıq", rows.get(1).get(7));
        assertEquals("Salam! Səhifənizdə \"qrafik\" gördük.\nYazılışı özünüz düzürsünüz?", rows.get(1).get(8));
        assertEquals("replaced with v2 2026-12-03 17:26", rows.get(1).get(9));
        assertEquals(10, rows.get(3).size());
        assertEquals("", rows.get(3).get(9));
    }

    @Test
    void mapsStatusToStage() {
        assertEquals("TARGET", PipelineCsv.stageFromStatus(""));
        assertEquals("TARGET", PipelineCsv.stageFromStatus(null));
        assertEquals("WRITTEN", PipelineCsv.stageFromStatus("sent 2026-12-03 19:42"));
        assertEquals("REPLIED", PipelineCsv.stageFromStatus("replied 2026-12-04"));
        assertEquals("TARGET", PipelineCsv.stageFromStatus("replaced with v2 2026-12-03 17:26"));
        assertEquals("TARGET", PipelineCsv.stageFromStatus("skipped: closed"));
        assertEquals("TARGET", PipelineCsv.stageFromStatus("göndərilməyib"));
        assertEquals(Instant.parse("2026-12-03T15:42:00Z"), PipelineCsv.statusTime("sent 2026-12-03 19:42"));
        assertNull(PipelineCsv.statusTime("skipped: closed"));
    }

    @Test
    void mapsFieldsFromTheSample() {
        List<List<String>> rows = PipelineCsv.parse(SAMPLE);
        assertEquals("elux.barbershop", PipelineCsv.handle(rows.get(1).get(4)));
        assertEquals("second.salon", PipelineCsv.handle(rows.get(2).get(4)));
        assertNull(PipelineCsv.handle(rows.get(3).get(4)));
        assertEquals(1400, PipelineCsv.followers("1.4K"));
        assertEquals(22200, PipelineCsv.followers("22.2K"));
        assertNull(PipelineCsv.followers(""));
        assertEquals("info@second.az", PipelineCsv.email(rows.get(2).get(6)));
        assertEquals("+994 50 859 90 97", PipelineCsv.phone(rows.get(2).get(6)));
        assertEquals("+994 70 807 70 78", PipelineCsv.phone(rows.get(1).get(6)));
        assertNotNull(PipelineCsv.intOrNull("3"));
    }
}
