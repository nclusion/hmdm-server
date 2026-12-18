package com.hmdm.notification;

import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.notification.persistence.mapper.NotificationMapper;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.RowBounds;
import org.junit.Test;

import javax.sql.rowset.CachedRowSet;
import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;

import static com.hmdm.notification.PushLogCapture.*;
import static org.junit.Assert.*;

public class PushPersistenceTest {
    private static final BigDecimal DEADLINE = new BigDecimal("1800000000.000000001");

    @Test
    public void pendingQueueBindsCorrelationAlongsideUnchangedPayload() {
        Configuration config = new Configuration();
        config.addMapper(NotificationMapper.class);
        PushMessage message = new PushMessage("synthetic-type", CONTENT, 987654);
        message.setCorrelationId(ID);
        message.setDeadline(DEADLINE);
        BoundSql insert = config.getMappedStatement(NotificationMapper.class.getName() + ".insertPushMessage")
                .getBoundSql(message);
        assertEquals("correlationId", insert.getParameterMappings().get(3).getProperty());
        assertTrue(insert.getSql().contains("correlationId, deadline"));
        assertEquals("deadline", insert.getParameterMappings().get(4).getProperty());
        assertEquals(CONTENT, message.getPayload());
    }

    @Test
    public void bothDeliveryQueriesReadPostgresColumnNamesAndLegacyNulls() throws Exception {
        Configuration config = new Configuration();
        config.addMapper(NotificationMapper.class);
        for (String query : new String[]{"getPendingMessagesById", "getPendingMessagesByNumber"}) {
            MappedStatement select = config.getMappedStatement(NotificationMapper.class.getName() + "." + query);
            BoundSql pending = select.getBoundSql(null);
            assertTrue(pending.getSql().contains("deadline IS NULL OR pushMessages.deadline > ?"));
            assertTrue(pending.getParameterMappings().stream().anyMatch(p -> "now".equals(p.getProperty())));
            RowSetMetaDataImpl columns = new RowSetMetaDataImpl();
            columns.setColumnCount(3);
            columns.setColumnName(3, "deadline");
            columns.setColumnLabel(3, "deadline");
            columns.setColumnType(3, Types.NUMERIC);
            for (int i = 1; i <= 2; i++) {
                String name = i == 1 ? "correlationid" : "payload";
                columns.setColumnName(i, name);
                columns.setColumnLabel(i, name);
                columns.setColumnType(i, Types.VARCHAR);
            }
            CachedRowSet rows = RowSetProvider.newFactory().createCachedRowSet();
            rows.setMetaData(columns);
            for (String id : new String[]{null, ID}) {
                rows.moveToInsertRow();
                rows.updateString(1, id);
                rows.updateString(2, CONTENT);
                if (id == null) rows.updateNull(3);
                else rows.updateBigDecimal(3, DEADLINE);
                rows.insertRow();
                rows.moveToCurrentRow();
            }
            rows.beforeFirst();
            // CachedRowSet does not implement isClosed(), which MyBatis checks before each row.
            ResultSet resultSet = proxy(ResultSet.class, (self, method, args) ->
                    "isClosed".equals(method.getName()) ? false : method.invoke(rows, args));
            Statement statement = proxy(Statement.class, (self, method, args) ->
                    "getResultSet".equals(method.getName()) ? resultSet : null);
            List<PushMessage> result = config.newResultSetHandler(null, select, RowBounds.DEFAULT, null, null,
                    select.getBoundSql(null)).handleResultSets(statement);
            assertEquals(2, result.size());
            assertEquals(1, result.stream().filter(row -> ID.equals(row.getCorrelationId())).count());
            for (PushMessage row : result) {
                assertEquals(CONTENT, row.getPayload());
                assertEquals(ID.equals(row.getCorrelationId()) ? DEADLINE : null, row.getDeadline());
                assertEquals(4, java.util.UUID.fromString(row.getCorrelationId()).version());
            }
        }
    }
}
