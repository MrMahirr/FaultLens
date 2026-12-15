package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class UserAccountConflictsTest {
    @Test
    void mapsHibernateConstraintNameForEmailAndUsername() {
        var emailViolation = new DataIntegrityViolationException("insert failed",
                new ConstraintViolationException("duplicate key", new SQLException("dup"), "idx_users_email_lower"));
        assertThat(UserAccountConflicts.toConflict(emailViolation))
                .isPresent()
                .get()
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");

        var qualifiedEmail = new DataIntegrityViolationException("insert failed",
                new ConstraintViolationException("duplicate key", new SQLException("dup"), "public.idx_users_email_lower"));
        assertThat(UserAccountConflicts.toConflict(qualifiedEmail))
                .isPresent()
                .get()
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");

        var usernameViolation = new DataIntegrityViolationException("insert failed",
                new ConstraintViolationException(
                        "ERROR: duplicate key value violates unique constraint \"idx_users_username_lower\" "
                                + "Detail: Key (lower(username))=(myemail) already exists.",
                        new SQLException("Key (lower(username))=(myemail) already exists."),
                        "idx_users_username_lower"));
        assertThat(UserAccountConflicts.toConflict(usernameViolation))
                .isPresent()
                .get()
                .hasFieldOrPropertyWithValue("errorCode", "USERNAME_TAKEN");

        var legacyKey = new DataIntegrityViolationException("insert failed",
                new ConstraintViolationException("duplicate key", new SQLException("dup"), "users_username_key"));
        assertThat(UserAccountConflicts.toConflict(legacyKey))
                .isPresent()
                .get()
                .hasFieldOrPropertyWithValue("errorCode", "USERNAME_TAKEN");
    }

    @Test
    void doesNotMisclassifyNonUniqueOrCheckConstraintsMentioningEmail() {
        var emailCheck = new DataIntegrityViolationException("check failed",
                new ConstraintViolationException(
                        "new row for relation \"users\" violates check constraint \"users_email_not_blank\"",
                        new SQLException("users_email_not_blank"),
                        "users_email_not_blank"));
        assertThat(UserAccountConflicts.toConflict(emailCheck)).isEmpty();

        var rawEmailCheck = new DataIntegrityViolationException(
                "ERROR: new row for relation \"users\" violates check constraint \"users_email_not_blank\"");
        assertThat(UserAccountConflicts.toConflict(rawEmailCheck)).isEmpty();

        var genericEmailWord = new DataIntegrityViolationException("email column failed an unrelated check");
        assertThat(UserAccountConflicts.toConflict(genericEmailWord)).isEmpty();
    }

    @Test
    void matchesExplicitConstraintNamesInRawMessagesWithoutSubstringMistakes() {
        var usernameContainingWordEmail = new DataIntegrityViolationException(
                "ERROR: duplicate key value violates unique constraint \"idx_users_username_lower\"\n"
                        + "Detail: Key (lower(username))=(email_user) already exists.");
        assertThat(UserAccountConflicts.toConflict(usernameContainingWordEmail))
                .isPresent()
                .get()
                .hasFieldOrPropertyWithValue("errorCode", "USERNAME_TAKEN");

        var emailIndex = new DataIntegrityViolationException(
                "ERROR: duplicate key value violates unique constraint \"idx_users_email_lower\"");
        assertThat(UserAccountConflicts.toConflict(emailIndex))
                .isPresent()
                .get()
                .hasFieldOrPropertyWithValue("errorCode", "EMAIL_TAKEN");
    }
}
