package com.hmdm.notification;

import com.hmdm.notification.persistence.mapper.NotificationMapper;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.plugin.persistence.mapper.PluginMapper;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.plugins.messaging.persistence.mapper.MessageMapper;
import com.hmdm.plugins.push.persistence.mapper.PushMessageMapper;
import com.hmdm.plugins.push.persistence.mapper.PushScheduleMapper;
import org.apache.ibatis.logging.Log;
import org.apache.ibatis.logging.LogFactory;
import org.apache.ibatis.logging.jdbc.PreparedStatementLogger;
import org.apache.ibatis.logging.jdbc.ResultSetLogger;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.junit.Test;

import javax.sql.rowset.CachedRowSet;
import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Types;

import static org.junit.Assert.*;

public class PushDiagnosticsTest extends PushLogCapture {
    @Test
    public void myBatisJdbcParametersAndResultRowsStayOutOfDebugAndTrace() throws Exception {
        for (Class<?> mapper : new Class<?>[]{NotificationMapper.class, DeviceMapper.class, UserMapper.class,
                ConfigurationMapper.class, PluginMapper.class, PushMessageMapper.class, PushScheduleMapper.class, MessageMapper.class}) {
            Log log = LogFactory.getLog(mapper.getName() + ".query");
            PreparedStatement statement = PreparedStatementLogger.newInstance(
                    proxy(PreparedStatement.class, (self, method, args) -> "execute".equals(method.getName()) ? false : null),
                    log, 1);
            statement.setString(1, CONTENT);
            statement.setString(2, DEVICE);
            statement.execute();
            CachedRowSet rows = RowSetProvider.newFactory().createCachedRowSet();
            RowSetMetaDataImpl columns = new RowSetMetaDataImpl();
            columns.setColumnCount(1);
            columns.setColumnType(1, Types.VARCHAR);
            columns.setColumnName(1, "payload");
            rows.setMetaData(columns);
            rows.moveToInsertRow();
            rows.updateString(1, CONTENT);
            rows.insertRow();
            rows.moveToCurrentRow();
            rows.beforeFirst();
            ResultSet result = ResultSetLogger.newInstance(rows, log, 1);
            assertTrue(result.next());
            assertEquals(CONTENT, result.getString(1));
        }
        Logger.getLogger("org.apache.activemq.transport.mqtt.MQTTProtocolConverter").error(CONTENT);
        PushLog.failed(ID, PushLog.Stage.API, null, PushLog.Code.SEND_FAILED);
        expect(Level.ERROR, ID);
    }
}
