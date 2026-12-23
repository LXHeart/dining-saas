package com.dining.saas.module.merchant.service;

import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import javax.sql.DataSource;
import java.sql.*;

/** MySQL's driver rejects executeUpdate on a read-only connection, including transaction control. */
final class OpeningCoverageReadTransaction extends DataSourceTransactionManager {
    OpeningCoverageReadTransaction(DataSource source){super(source);}
    @Override protected void prepareTransactionalConnection(Connection connection,TransactionDefinition definition)throws SQLException {
        if(!definition.isReadOnly())throw new SQLException("Coverage diagnostics require read-only transactions");
        try(Statement statement=connection.createStatement()){statement.execute("SET TRANSACTION READ ONLY");}
    }
}
