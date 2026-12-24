#!/bin/sh
# Gives and takes the super owner right (P11 / 22): a user in platform_owners has no quota in
# the workspaces. Only the owner of the installation gives it, by hand and as the schema owner; the
# application role can read the table, nothing else (V46__workspace_quotas.sql).
#
# Usage:
#   super-owner.sh grant <username>    needs a live, activated account with a verified e-mail
#   super-owner.sh revoke <username>
#   super-owner.sh list
#
# Usernames match regardless of case. Granting twice or revoking what is not there changes nothing
# and exits with 1 (the reason on stderr); a wrong call prints the usage and exits with 2; an error
# of psql keeps its own non-zero exit code.
#
# Environment: PGHOST, PGPORT, PGDATABASE, PGUSER and PGPASSWORD as psql reads them. PGUSER must be
# the schema owner (DB_OWNER_USER of the backend), not faultlens_app. Development: deploy/APP_ROLE.md.
set -eu

usage() {
    {
        echo "Usage: super-owner.sh grant <username>"
        echo "       super-owner.sh revoke <username>"
        echo "       super-owner.sh list"
    } >&2
    exit 2
}

[ $# -ge 1 ] || usage
action="$1"
case "$action" in
    grant | revoke) [ $# -eq 2 ] && [ -n "$2" ] || usage ;;
    list) [ $# -eq 1 ] || usage ;;
    *) usage ;;
esac
name="${2:-}"

# The name is a psql variable, quoted by :'name' (never pasted into the SQL text). The SQL comes
# through stdin because -c does not interpolate variables. psql ignores an argument of \quit and
# exits with 0, so a refusal is told to stderr with \warn, a success to stdout with \echo, and the
# shell takes an empty stdout for "nothing changed". \gset fails on no rows, hence aggregates.
case "$action" in
    grant)
        out=$(psql -X -q -v ON_ERROR_STOP=1 -v VERBOSITY=terse -v name="$name" <<'SQL'
SELECT count(*) > 0 AS found,
       coalesce(max(id), 0) AS user_id,
       coalesce(max(username), '') AS username,
       coalesce(max(CASE WHEN deleted_at IS NOT NULL THEN 'the account is deleted'
                         WHEN activated_at IS NULL THEN 'the account is not activated'
                         WHEN email_verified_at IS NULL THEN 'the e-mail address is not verified'
                    END), '') AS problem
  FROM users WHERE lower(username) = lower(:'name')
\gset
SELECT :'problem' <> '' AS refused
\gset
\if :found
    \if :refused
        \warn Not granted: :problem.
    \else
        WITH inserted AS (
            INSERT INTO platform_owners (user_id, note) VALUES (:user_id, 'granted with super-owner.sh')
            ON CONFLICT DO NOTHING
            RETURNING 1)
        SELECT count(*) > 0 AS granted FROM inserted
        \gset
        \if :granted
            \echo Granted: :username is a super owner now.
        \else
            \warn Nothing changed: :username is a super owner already.
        \endif
    \endif
\else
    \warn Not granted: no such user.
\endif
SQL
        )
        ;;
    revoke)
        out=$(psql -X -q -v ON_ERROR_STOP=1 -v VERBOSITY=terse -v name="$name" <<'SQL'
WITH deleted AS (
    DELETE FROM platform_owners
     WHERE user_id IN (SELECT id FROM users WHERE lower(username) = lower(:'name'))
    RETURNING 1)
SELECT count(*) > 0 AS revoked FROM deleted
\gset
\if :revoked
    \echo Revoked: the user is no super owner any more.
\else
    \warn Nothing changed: no such user, or the user is no super owner.
\endif
SQL
        )
        ;;
    list)
        exec psql -X -q -v ON_ERROR_STOP=1 -v VERBOSITY=terse <<'SQL'
SELECT u.username, o.granted_at, o.note, u.deleted_at AS account_deleted_at
  FROM platform_owners o JOIN users u ON u.id = o.user_id
 ORDER BY o.granted_at, u.username;
SQL
        ;;
esac

[ -n "$out" ] || exit 1
echo "$out"
