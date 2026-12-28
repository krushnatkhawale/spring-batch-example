package play.with.integration.metadata;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.jdbc.core.JdbcTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Component
public class BatchMetadataTools {

    private static final Logger logger = LoggerFactory.getLogger(BatchMetadataTools.class);
    private static final int MAX_FILE_DETAILS = 100;

    private static final String DAILY_SUMMARY_SQL = """
            SELECT COUNT(*) AS TOTAL_JOBS,
                   SUM(CASE WHEN e.STATUS = 'COMPLETED' THEN 1 ELSE 0 END) AS COMPLETED_JOBS,
                   SUM(CASE WHEN e.STATUS <> 'COMPLETED' THEN 1 ELSE 0 END) AS UNSUCCESSFUL_JOBS,
                   SUM(CASE WHEN e.STATUS = 'COMPLETED' THEN COALESCE(s.READ_COUNT, 0) ELSE 0 END) AS RECORDS_READ,
                   SUM(CASE WHEN e.STATUS = 'COMPLETED' THEN COALESCE(s.WRITE_COUNT, 0) ELSE 0 END) AS RECORDS_WRITTEN
            FROM BATCH_JOB_EXECUTION e
            JOIN BATCH_JOB_EXECUTION_PARAMS p
              ON p.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
             AND p.PARAMETER_NAME = 'input.file.name'
            LEFT JOIN (
                SELECT JOB_EXECUTION_ID, SUM(READ_COUNT) AS READ_COUNT, SUM(WRITE_COUNT) AS WRITE_COUNT
                FROM BATCH_STEP_EXECUTION
                GROUP BY JOB_EXECUTION_ID
            ) s ON s.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
            WHERE e.END_TIME >= ? AND e.END_TIME < ?
            """;

    private static final String FILE_DETAILS_SQL = """
            SELECT p.PARAMETER_VALUE AS INPUT_FILE,
                   e.STATUS,
                   e.EXIT_CODE,
                   e.EXIT_MESSAGE,
                   e.START_TIME,
                   e.END_TIME,
                   COALESCE(s.READ_COUNT, 0) AS RECORDS_READ,
                   COALESCE(s.WRITE_COUNT, 0) AS RECORDS_WRITTEN
            FROM BATCH_JOB_EXECUTION e
            JOIN BATCH_JOB_EXECUTION_PARAMS p
              ON p.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
             AND p.PARAMETER_NAME = 'input.file.name'
            LEFT JOIN (
                SELECT JOB_EXECUTION_ID, SUM(READ_COUNT) AS READ_COUNT, SUM(WRITE_COUNT) AS WRITE_COUNT
                FROM BATCH_STEP_EXECUTION
                GROUP BY JOB_EXECUTION_ID
            ) s ON s.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
            WHERE e.END_TIME >= ? AND e.END_TIME < ?
            ORDER BY e.END_TIME DESC
            LIMIT ?
            """;

    private static final String RANGE_FILE_DETAILS_SQL = """
            SELECT p.PARAMETER_VALUE AS INPUT_FILE,
                   e.STATUS,
                   e.EXIT_CODE,
                   e.EXIT_MESSAGE,
                   e.START_TIME,
                   e.END_TIME,
                   COALESCE(s.READ_COUNT, 0) AS RECORDS_READ,
                   COALESCE(s.WRITE_COUNT, 0) AS RECORDS_WRITTEN
            FROM BATCH_JOB_EXECUTION e
            JOIN BATCH_JOB_EXECUTION_PARAMS p
              ON p.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
             AND p.PARAMETER_NAME = 'input.file.name'
            LEFT JOIN (
                SELECT JOB_EXECUTION_ID, SUM(READ_COUNT) AS READ_COUNT, SUM(WRITE_COUNT) AS WRITE_COUNT
                FROM BATCH_STEP_EXECUTION
                GROUP BY JOB_EXECUTION_ID
            ) s ON s.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
            WHERE e.END_TIME >= ? AND e.END_TIME < ?
            ORDER BY e.END_TIME DESC
            """;

    private static final String LATEST_FILE_DETAILS_SQL = """
            SELECT p.PARAMETER_VALUE AS INPUT_FILE,
                   e.STATUS,
                   e.EXIT_CODE,
                   e.EXIT_MESSAGE,
                   e.START_TIME,
                   e.END_TIME,
                   COALESCE(s.READ_COUNT, 0) AS RECORDS_READ,
                   COALESCE(s.WRITE_COUNT, 0) AS RECORDS_WRITTEN
            FROM BATCH_JOB_EXECUTION e
            JOIN BATCH_JOB_EXECUTION_PARAMS p
              ON p.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
             AND p.PARAMETER_NAME = 'input.file.name'
            LEFT JOIN (
                SELECT JOB_EXECUTION_ID, SUM(READ_COUNT) AS READ_COUNT, SUM(WRITE_COUNT) AS WRITE_COUNT
                FROM BATCH_STEP_EXECUTION
                GROUP BY JOB_EXECUTION_ID
            ) s ON s.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
            WHERE e.END_TIME IS NOT NULL
            ORDER BY e.END_TIME DESC, e.JOB_EXECUTION_ID DESC
            LIMIT ?
            """;

    private static final String LATEST_FAILED_FILE_DETAILS_SQL = """
            SELECT p.PARAMETER_VALUE AS INPUT_FILE,
                   e.STATUS,
                   e.EXIT_CODE,
                   e.EXIT_MESSAGE,
                   e.START_TIME,
                   e.END_TIME,
                   COALESCE(s.READ_COUNT, 0) AS RECORDS_READ,
                   COALESCE(s.WRITE_COUNT, 0) AS RECORDS_WRITTEN
            FROM BATCH_JOB_EXECUTION e
            JOIN BATCH_JOB_EXECUTION_PARAMS p
              ON p.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
             AND p.PARAMETER_NAME = 'input.file.name'
            LEFT JOIN (
                SELECT JOB_EXECUTION_ID, SUM(READ_COUNT) AS READ_COUNT, SUM(WRITE_COUNT) AS WRITE_COUNT
                FROM BATCH_STEP_EXECUTION
                GROUP BY JOB_EXECUTION_ID
            ) s ON s.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
            WHERE e.STATUS = 'FAILED' AND e.END_TIME IS NOT NULL
            ORDER BY e.END_TIME DESC, e.JOB_EXECUTION_ID DESC
            LIMIT ?
            """;

    private final JdbcTemplate jdbcTemplate;

    public BatchMetadataTools(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Tool(description = "Get counts of completed and unsuccessful batch files and record totals for today, with up to 100 most recent per-file details.")
    public DailyBatchSummary getTodaysBatchSummary() {
        logger.info("Tool called: getTodaysBatchSummary");
        return getBatchSummaryForDate(LocalDate.now());
    }

    @Tool(description = "Get counts of completed and unsuccessful batch files and record totals for a date, with up to 100 most recent per-file details.")
    public DailyBatchSummary getBatchSummaryForDate(
            @ToolParam(description = "Date to query in ISO format YYYY-MM-DD") String date) {
        logger.info("Tool called: getBatchSummaryForDate, date={}", date);
        return getBatchSummaryForDate(LocalDate.parse(date));
    }

    @Tool(description = "List every batch file job execution from an inclusive start date through an inclusive end date. Returns totals and all matching file details without the single-day 100-file limit.")
    public DateRangeBatchSummary getBatchSummaryForDateRange(
            @ToolParam(description = "Inclusive start date in ISO format YYYY-MM-DD") String startDate,
            @ToolParam(description = "Inclusive end date in ISO format YYYY-MM-DD") String endDate) {
        logger.info("Tool called: getBatchSummaryForDateRange, startDate={}, endDate={}", startDate, endDate);
        LocalDate start = LocalDate.parse(startDate);
        LocalDate end = LocalDate.parse(endDate);
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("endDate must be on or after startDate");
        }

        LocalDateTime startTimestamp = start.atStartOfDay();
        LocalDateTime endTimestamp = end.plusDays(1).atStartOfDay();
        Timestamp startParameter = Timestamp.valueOf(startTimestamp);
        Timestamp endParameter = Timestamp.valueOf(endTimestamp);

        SummaryCounts counts = getSummaryCounts(startParameter, endParameter);
        List<FileExecutionSummary> files = jdbcTemplate.query(
                RANGE_FILE_DETAILS_SQL,
                this::mapFileExecutionSummary,
                startParameter,
                endParameter);

        DateRangeBatchSummary summary = new DateRangeBatchSummary(
                start,
                end,
                counts.completedJobs(),
                counts.unsuccessfulJobs(),
                counts.recordsRead(),
                counts.recordsWritten(),
                files);
        logger.info(
                "Tool result: getBatchSummaryForDateRange, jobs={}, details={}",
                counts.totalJobs(),
                files.size());
        return summary;
    }

    @Tool(description = "Get a report of the most recently finished batch file job runs, including successful and failed runs, ordered newest first regardless of date. Use this for requests such as 'last 4 runs'; do not apply a date or from-date filter.")
    public LatestBatchRunsSummary getLatestBatchRuns(
            @ToolParam(description = "Number of most recent runs to return, from 1 to 100") int count) {
        logger.info("Tool called: getLatestBatchRuns, count={}", count);
        if (count < 1 || count > MAX_FILE_DETAILS) {
            throw new IllegalArgumentException("count must be between 1 and " + MAX_FILE_DETAILS);
        }

        List<FileExecutionSummary> files = jdbcTemplate.query(
                LATEST_FILE_DETAILS_SQL,
                this::mapFileExecutionSummary,
                count);
        LatestBatchRunsSummary summary = summarizeLatestRuns(count, files);
        logger.info(
                "Tool result: getLatestBatchRuns, requested={}, returned={}, completed={}, unsuccessful={}",
                count,
                files.size(),
                summary.completedRuns(),
                summary.unsuccessfulRuns());
        return summary;
    }

    private LatestBatchRunsSummary summarizeLatestRuns(int count, List<FileExecutionSummary> runs) {
        int completedRuns = (int) runs.stream()
                .filter(run -> "COMPLETED".equals(run.status()))
                .count();
        int unsuccessfulRuns = runs.size() - completedRuns;
        long recordsRead = runs.stream()
                .filter(run -> "COMPLETED".equals(run.status()))
                .mapToLong(FileExecutionSummary::recordsRead)
                .sum();
        long recordsWritten = runs.stream()
                .filter(run -> "COMPLETED".equals(run.status()))
                .mapToLong(FileExecutionSummary::recordsWritten)
                .sum();
        return new LatestBatchRunsSummary(
                count,
                runs.size(),
                completedRuns,
                unsuccessfulRuns,
                recordsRead,
                recordsWritten,
                runs);
    }

    @Tool(description = "Get the most recent failed batch file job runs, ordered newest first, regardless of date. Use this whenever asked why the last/latest failed run failed; results include Spring Batch EXIT_CODE and EXIT_MESSAGE from BATCH_JOB_EXECUTION.")
    public LatestBatchRunsSummary getLatestFailedBatchRuns(
            @ToolParam(description = "Number of most recent failed runs to return, from 1 to 100") int count) {
        logger.info("Tool called: getLatestFailedBatchRuns, count={}", count);
        if (count < 1 || count > MAX_FILE_DETAILS) {
            throw new IllegalArgumentException("count must be between 1 and " + MAX_FILE_DETAILS);
        }

        List<FileExecutionSummary> runs = jdbcTemplate.query(
                LATEST_FAILED_FILE_DETAILS_SQL,
                this::mapFileExecutionSummary,
                count);
        LatestBatchRunsSummary summary = summarizeLatestRuns(count, runs);
        logger.info(
                "Tool result: getLatestFailedBatchRuns, requested={}, returned={}",
                count,
                runs.size());
        return summary;
    }

    private DailyBatchSummary getBatchSummaryForDate(LocalDate date) {
        LocalDateTime start = date.atStartOfDay();
        LocalDateTime end = date.plusDays(1).atStartOfDay();
        Timestamp startTimestamp = Timestamp.valueOf(start);
        Timestamp endTimestamp = Timestamp.valueOf(end);

        SummaryCounts counts = getSummaryCounts(startTimestamp, endTimestamp);

        List<FileExecutionSummary> files = jdbcTemplate.query(
                FILE_DETAILS_SQL,
                this::mapFileExecutionSummary,
                startTimestamp,
                endTimestamp,
                MAX_FILE_DETAILS);

        DailyBatchSummary summary = new DailyBatchSummary(
                date,
                counts.completedJobs(),
                counts.unsuccessfulJobs(),
                counts.recordsRead(),
                counts.recordsWritten(),
                files,
                counts.totalJobs() > files.size());
        logger.info(
                "Tool result: daily summary, date={}, jobs={}, details={}, truncated={}",
                date,
                counts.totalJobs(),
                files.size(),
                summary.fileDetailsTruncated());
        return summary;
    }

    private SummaryCounts getSummaryCounts(Timestamp start, Timestamp end) {
        return jdbcTemplate.queryForObject(
                DAILY_SUMMARY_SQL,
                (resultSet, rowNumber) -> new SummaryCounts(
                        resultSet.getInt("TOTAL_JOBS"),
                        resultSet.getInt("COMPLETED_JOBS"),
                        resultSet.getInt("UNSUCCESSFUL_JOBS"),
                        resultSet.getLong("RECORDS_READ"),
                        resultSet.getLong("RECORDS_WRITTEN")),
                start,
                end);
    }

    private FileExecutionSummary mapFileExecutionSummary(
            ResultSet resultSet,
            int rowNumber) throws SQLException {
        return new FileExecutionSummary(
                resultSet.getString("INPUT_FILE"),
                resultSet.getString("STATUS"),
                resultSet.getString("EXIT_CODE"),
                resultSet.getString("EXIT_MESSAGE"),
                resultSet.getObject("START_TIME", LocalDateTime.class),
                resultSet.getObject("END_TIME", LocalDateTime.class),
                resultSet.getLong("RECORDS_READ"),
                resultSet.getLong("RECORDS_WRITTEN"));
    }

    private record SummaryCounts(
            int totalJobs,
            int completedJobs,
            int unsuccessfulJobs,
            long recordsRead,
            long recordsWritten) {
    }

    public record DailyBatchSummary(
            LocalDate date,
            int completedFiles,
            int unsuccessfulFiles,
            long recordsRead,
            long recordsWritten,
            List<FileExecutionSummary> files,
            boolean fileDetailsTruncated) {
    }

    public record DateRangeBatchSummary(
            LocalDate startDate,
            LocalDate endDate,
            int completedFiles,
            int unsuccessfulFiles,
            long recordsRead,
            long recordsWritten,
            List<FileExecutionSummary> files) {
    }

    public record LatestBatchRunsSummary(
            int requestedRuns,
            int returnedRuns,
            int completedRuns,
            int unsuccessfulRuns,
            long recordsRead,
            long recordsWritten,
            List<FileExecutionSummary> runs) {
    }

    public record FileExecutionSummary(
            String inputFile,
            String status,
            String exitCode,
            String exitMessage,
            LocalDateTime startTime,
            LocalDateTime endTime,
            long recordsRead,
            long recordsWritten) {
    }
}
