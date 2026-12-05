# Create the single Superadmin account on first database start.
# Run by the MySQL container as /docker-entrypoint-initdb.d/02-seed.sh (see docker-compose.yml).
#
# Env: SUPERADMIN_PASSWORD (required), SUPERADMIN_USERNAME (default: superadmin),
#      SUPERADMIN_EMAIL (default: superadmin@example.com), MYSQL_ROOT_PASSWORD (required).
# Does nothing if a Superadmin already exists. The password is stored as a
# SHA-256 hex hash, matching AuthenticationController.

set -euo pipefail

: "${SUPERADMIN_PASSWORD:?SUPERADMIN_PASSWORD must be set}"
SUPERADMIN_USERNAME="${SUPERADMIN_USERNAME:-superadmin}"
SUPERADMIN_EMAIL="${SUPERADMIN_EMAIL:-superadmin@example.com}"

HASH=$(printf '%s' "$SUPERADMIN_PASSWORD" | sha256sum | cut -d' ' -f1)

mysql -uroot -p"$MYSQL_ROOT_PASSWORD" IBDCServer_db <<SQL
INSERT INTO users (user_id, username_or_email, email, password_hash, is_admin, is_superadmin)
SELECT UUID(), '${SUPERADMIN_USERNAME}', '${SUPERADMIN_EMAIL}', '${HASH}', 1, 1
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM users WHERE is_superadmin = 1);
SQL