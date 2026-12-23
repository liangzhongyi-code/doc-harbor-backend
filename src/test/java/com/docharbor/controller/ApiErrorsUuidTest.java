package com.docharbor.controller;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.UncategorizedSQLException;
import static org.junit.jupiter.api.Assertions.*;

class ApiErrorsUuidTest {
    @Test void malformedUuidIsMissingForBothJdbcExceptionClassifications(){
        var errors=new ApiErrors();
        SQLException sql=new SQLException("ERROR: invalid input syntax for type uuid: abc","22P02");
        assertEquals(404,errors.integrity(new DataIntegrityViolationException("query",sql)).getStatusCode().value());
        assertEquals(404,errors.database(new UncategorizedSQLException("query","SELECT",sql)).getStatusCode().value());
    }

    @Test void unrelatedInvalidTextAndUniqueConstraintsAreNotClassifiedAsMissing(){
        var errors=new ApiErrors();
        assertEquals(409,errors.integrity(new DataIntegrityViolationException("json",new SQLException("invalid input syntax for type json","22P02"))).getStatusCode().value());
        assertEquals(409,errors.integrity(new DataIntegrityViolationException("unique",new SQLException("duplicate key","23505"))).getStatusCode().value());
        assertEquals(503,errors.database(new UncategorizedSQLException("query","SELECT",new SQLException("could not connect","08006"))).getStatusCode().value());
    }
}
