package com.teamtask.app.config;

import com.teamtask.common.tenant.TenantContext;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

public class TenantBindingTransactionManager extends DataSourceTransactionManager {

    public TenantBindingTransactionManager(DataSource dataSource) {
        super(dataSource);
    }

    @Override
    protected void prepareSynchronization(DefaultTransactionStatus status, TransactionDefinition definition) {
        super.prepareSynchronization(status, definition);
        if (!status.isNewTransaction()) {
            return;
        }
        Long tenantId = TenantContext.get();
        if (tenantId == null) {
            return;
        }
        Object bound = TransactionSynchronizationManager.getResource(obtainDataSource());
        if (!(bound instanceof ConnectionHolder holder) || holder.getConnection() == null) {
            throw new org.springframework.transaction.TransactionSystemException("transaction has no connection");
        }
        bind(holder.getConnection(), tenantId);
    }

    private static void bind(Connection connection, long tenantId) {
        try (PreparedStatement statement = connection.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
            statement.setString(1, Long.toString(tenantId));
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    throw new org.springframework.transaction.TransactionSystemException("set_config returned no row");
                }
            }
        } catch (SQLException ex) {
            throw new org.springframework.transaction.TransactionSystemException("failed to set app.tenant_id", ex);
        }
    }
}
