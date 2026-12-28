package org.panelweft.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;

/** Map the current row to a detached value before the cursor closes. */
@FunctionalInterface
public interface RowMapper<T> {
    T map(ResultSet row) throws SQLException;
}
