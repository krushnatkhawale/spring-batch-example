package play.with.integration.metadata;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BatchMetadataToolsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 17);

    private JdbcTemplate jdbcTemplate;
    private BatchMetadataTools tools;

    @BeforeEach
    void setUp() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:metadata-test;DB_CLOSE_DELAY=-1");
        jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS BATCH_JOB_EXECUTION (
                    JOB_EXECUTION_ID BIGINT PRIMARY KEY,
                    STATUS VARCHAR(10),
                    EXIT_CODE VARCHAR(2500),
                    EXIT_MESSAGE VARCHAR(2500),
                    START_TIME TIMESTAMP,
                    END_TIME TIMESTAMP
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS BATCH_JOB_EXECUTION_PARAMS (
                    JOB_EXECUTION_ID BIGINT,
                    PARAMETER_NAME VARCHAR(100),
                    PARAMETER_VALUE VARCHAR(2500)
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS BATCH_STEP_EXECUTION (
                    JOB_EXECUTION_ID BIGINT,
                    READ_COUNT BIGINT,
                    WRITE_COUNT BIGINT
                )
                """);
        jdbcTemplate.update("DELETE FROM BATCH_STEP_EXECUTION");
        jdbcTemplate.update("DELETE FROM BATCH_JOB_EXECUTION_PARAMS");
        jdbcTemplate.update("DELETE FROM BATCH_JOB_EXECUTION");
        tools = new BatchMetadataTools(jdbcTemplate);
    }

    @Test
    void summarizesFinishedFileJobsAndTheirRecordCountsForDate() {
        insertExecution(1, "COMPLETED", "app-processed/a.txt", TODAY.atTime(8, 0), 12, 12);
        insertExecution(2, "COMPLETED", "app-processed/b.txt", TODAY.atTime(9, 0), 8, 7);
        insertExecution(3, "FAILED", "app-failed/c.txt", TODAY.atTime(10, 0), 3, 0);
        insertExecution(4, "COMPLETED", "app-processed/yesterday.txt", TODAY.minusDays(1).atTime(10, 0), 50, 50);

        BatchMetadataTools.DailyBatchSummary summary =
                tools.getBatchSummaryForDate(TODAY.toString());

        assertEquals(TODAY, summary.date());
        assertEquals(2, summary.completedFiles());
        assertEquals(1, summary.unsuccessfulFiles());
        assertEquals(20, summary.recordsRead());
        assertEquals(19, summary.recordsWritten());
        assertEquals(3, summary.files().size());
        assertFalse(summary.fileDetailsTruncated());
        assertEquals("app-failed/c.txt", summary.files().getFirst().inputFile());
    }

    @Test
    void rejectsDatesThatAreNotIsoFormatted() {
        assertThrows(DateTimeParseException.class, () -> tools.getBatchSummaryForDate("today"));
    }

    @Test
    void summarizesInclusiveDateRangeAndReturnsAllMatchingFileDetails() {
        LocalDate start = LocalDate.of(2026, 11, 1);
        LocalDate end = LocalDate.of(2026, 12, 10);
        insertExecution(1, "COMPLETED", "app-processed/start.txt", start.atTime(8, 0), 2, 2);
        insertExecution(2, "FAILED", "app-failed/end.txt", end.atTime(18, 0), 3, 0);
        insertExecution(3, "COMPLETED", "app-processed/before.txt", start.minusDays(1).atTime(23, 59), 5, 5);
        insertExecution(4, "COMPLETED", "app-processed/after.txt", end.plusDays(1).atStartOfDay(), 7, 7);
        for (int i = 0; i < 101; i++) {
            insertExecution(
                    5 + i,
                    "COMPLETED",
                    "app-processed/job-" + i + ".txt",
                    LocalDate.of(2026, 11, 17).atTime(9, 0).plusMinutes(i),
                    1,
                    1);
        }

        BatchMetadataTools.DateRangeBatchSummary summary =
                tools.getBatchSummaryForDateRange(start.toString(), end.toString());

        assertEquals(start, summary.startDate());
        assertEquals(end, summary.endDate());
        assertEquals(102, summary.completedFiles());
        assertEquals(1, summary.unsuccessfulFiles());
        assertEquals(103, summary.recordsRead());
        assertEquals(103, summary.recordsWritten());
        assertEquals(103, summary.files().size());
        assertTrue(summary.files().stream().anyMatch(file -> file.inputFile().endsWith("/start.txt")));
        assertTrue(summary.files().stream().anyMatch(file -> file.inputFile().endsWith("/end.txt")));
        assertFalse(summary.files().stream().anyMatch(file -> file.inputFile().endsWith("/before.txt")));
        assertFalse(summary.files().stream().anyMatch(file -> file.inputFile().endsWith("/after.txt")));
    }

    @Test
    void rejectsDateRangeWhenEndPrecedesStart() {
        assertThrows(
                IllegalArgumentException.class,
                () -> tools.getBatchSummaryForDateRange("2026-12-10", "2026-11-01"));
    }

    @Test
    void reportsLatestRunsAcrossAllDatesWithoutApplyingADateRange() {
        insertExecution(1, "COMPLETED", "oldest.txt", LocalDate.of(2020, 1, 1).atStartOfDay(), 10, 10);
        insertExecution(2, "FAILED", "second.txt", LocalDate.of(2021, 1, 1).atStartOfDay(), 5, 0);
        insertExecution(3, "COMPLETED", "third.txt", LocalDate.of(2022, 1, 1).atStartOfDay(), 7, 6);
        insertExecution(4, "COMPLETED", "fourth.txt", LocalDate.of(2023, 1, 1).atStartOfDay(), 3, 3);
        insertExecution(5, "COMPLETED", "latest.txt", LocalDate.of(2024, 1, 1).atStartOfDay(), 2, 2);

        BatchMetadataTools.LatestBatchRunsSummary summary = tools.getLatestBatchRuns(4);

        assertEquals(4, summary.requestedRuns());
        assertEquals(4, summary.returnedRuns());
        assertEquals(3, summary.completedRuns());
        assertEquals(1, summary.unsuccessfulRuns());
        assertEquals(12, summary.recordsRead());
        assertEquals(11, summary.recordsWritten());
        assertEquals(
                List.of("latest.txt", "fourth.txt", "third.txt", "second.txt"),
                summary.runs().stream().map(BatchMetadataTools.FileExecutionSummary::inputFile).toList());
    }

    @Test
    void reportsPersistedExitMessageForLatestFailedRun() {
        insertExecution(1, "FAILED", "older-failure.txt", LocalDate.of(2024, 1, 1).atStartOfDay(), 10, 0);
        insertExecution(2, "COMPLETED", "successful.txt", LocalDate.of(2025, 1, 1).atStartOfDay(), 5, 5);
        insertExecution(3, "FAILED", "latest-failure.txt", TODAY.atTime(17, 13), 147, 0);
        jdbcTemplate.update(
                "UPDATE BATCH_JOB_EXECUTION SET EXIT_CODE = ?, EXIT_MESSAGE = ? WHERE JOB_EXECUTION_ID = ?",
                "FAILED",
                "ResourceAccessException: Connection refused",
                3);

        BatchMetadataTools.LatestBatchRunsSummary summary = tools.getLatestFailedBatchRuns(1);

        assertEquals(1, summary.returnedRuns());
        assertEquals("latest-failure.txt", summary.runs().getFirst().inputFile());
        assertEquals("FAILED", summary.runs().getFirst().exitCode());
        assertEquals("ResourceAccessException: Connection refused", summary.runs().getFirst().exitMessage());
    }

    @Test
    void rejectsLatestRunCountsOutsideSupportedRange() {
        assertThrows(IllegalArgumentException.class, () -> tools.getLatestBatchRuns(0));
        assertThrows(IllegalArgumentException.class, () -> tools.getLatestBatchRuns(101));
    }

    private void insertExecution(
            long id,
            String status,
            String filename,
            LocalDateTime endTime,
            long recordsRead,
            long recordsWritten) {
        LocalDateTime startTime = endTime.minusMinutes(1);
        jdbcTemplate.update(
                "INSERT INTO BATCH_JOB_EXECUTION (JOB_EXECUTION_ID, STATUS, START_TIME, END_TIME) VALUES (?, ?, ?, ?)",
                id,
                status,
                Timestamp.valueOf(startTime),
                Timestamp.valueOf(endTime));
        jdbcTemplate.update(
                "INSERT INTO BATCH_JOB_EXECUTION_PARAMS (JOB_EXECUTION_ID, PARAMETER_NAME, PARAMETER_VALUE) VALUES (?, ?, ?)",
                id,
                "input.file.name",
                filename);
        jdbcTemplate.update(
                "INSERT INTO BATCH_STEP_EXECUTION (JOB_EXECUTION_ID, READ_COUNT, WRITE_COUNT) VALUES (?, ?, ?)",
                id,
                recordsRead,
                recordsWritten);
    }
}
