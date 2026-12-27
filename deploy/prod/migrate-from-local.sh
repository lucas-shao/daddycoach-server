#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
source "$SCRIPT_DIR/lib.sh"

ACTION=""
DRY_RUN=0
BUNDLE_DIR=""
SOURCE_ENV="${DADDYCOACH_LOCAL_ENV:-$SCRIPT_DIR/../local/.env}"
SOURCE_MEDIA_DIR="${DADDYCOACH_LOCAL_MEDIA_DIR:-}"
EXPECTED_VOICES=6
EXPECTED_PHOTOS=8
VERIFY_BASE_URL="${DADDYCOACH_VERIFY_BASE_URL:-https://daddycoach.me}"

usage() {
  cat <<'EOF'
Usage:
  # On the local Mac, export only real dad assets:
  bash deploy/prod/migrate-from-local.sh --export --out ./daddycoach-assets-export

  # On the production host, inspect then import into the fresh prod family:
  bash deploy/prod/migrate-from-local.sh --import --bundle ./daddycoach-assets-export --dry-run
  bash deploy/prod/migrate-from-local.sh --import --bundle ./daddycoach-assets-export

Production starts clean. This script never copies daily_check_in, activity_record,
weekly_plan, weekly_plan_item, or dad_note rows. --mode=full is refused.
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --export) ACTION="export" ;;
    --import) ACTION="import" ;;
    --dry-run) DRY_RUN=1 ;;
    --out|--bundle)
      BUNDLE_DIR="$2"
      shift
      ;;
    --source-env)
      SOURCE_ENV="$2"
      shift
      ;;
    --source-media-dir)
      SOURCE_MEDIA_DIR="$2"
      shift
      ;;
    --verify-base-url)
      VERIFY_BASE_URL="$2"
      shift
      ;;
    --mode=full|--mode=clean-test-data|--mode)
      echo "Refusing historical --mode flags. Production migration is assets-only: 6 BGM-mixed dad voices and 8 active comic dad photos." >&2
      exit 1
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage >&2
      exit 1
      ;;
  esac
  shift
done

if [[ -z "$ACTION" ]]; then
  echo "Specify --export or --import." >&2
  usage >&2
  exit 1
fi
if [[ -z "$BUNDLE_DIR" ]]; then
  echo "Specify --out (export) or --bundle (import)." >&2
  exit 1
fi

sql_escape() {
  printf "%s" "$1" | sed "s/'/''/g"
}

json_get() {
  python3 - "$1" "$2" <<'PY'
import json, sys
path, key = sys.argv[1], sys.argv[2]
with open(path, encoding="utf-8") as fh:
    data = json.load(fh)
cur = data
for part in key.split("."):
    cur = cur[part]
if isinstance(cur, (dict, list)):
    json.dump(cur, sys.stdout, ensure_ascii=False)
else:
    sys.stdout.write("" if cur is None else str(cur))
PY
}

local_psql() {
  docker exec -i daddycoach-postgres \
    psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"
}

prod_psql() {
  docker exec -i daddycoach-prod-postgres \
    psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"
}

copy_local_media() {
  local storage_key="$1"
  local dest="$2"
  mkdir -p "$(dirname "$dest")"
  if [[ -n "$SOURCE_MEDIA_DIR" ]]; then
    cp "$SOURCE_MEDIA_DIR/$storage_key" "$dest"
    return
  fi
  docker cp "daddycoach-server:/var/lib/daddycoach/media/${storage_key}" "$dest"
}

copy_prod_media() {
  local src="$1"
  local storage_key="$2"
  docker exec daddycoach-prod-server mkdir -p "/var/lib/daddycoach/media/$(dirname "$storage_key")"
  docker cp "$src" "daddycoach-prod-server:/var/lib/daddycoach/media/${storage_key}"
  docker exec -u root daddycoach-prod-server chown daddycoach:daddycoach "/var/lib/daddycoach/media/${storage_key}"
}

export_assets() {
  require_readable_env "$SOURCE_ENV"
  load_env_file "$SOURCE_ENV"
  : "${POSTGRES_USER:?POSTGRES_USER is required}"
  : "${POSTGRES_DB:?POSTGRES_DB is required}"
  require_docker_access

  mkdir -p "$BUNDLE_DIR/media"
  local family_id voice_count photo_count avatar_count celebration_count
  family_id="$(local_psql -Atc "SELECT id FROM family ORDER BY created_at LIMIT 1")"
  if [[ -z "$family_id" ]]; then
    echo "Local database has no family row." >&2
    exit 1
  fi

  # Real BGM-mixed clips are the active version=3 custom recordings.
  # Default placeholder slots stay on the source machine and are not exported.
  voice_count="$(local_psql -Atc "SELECT COUNT(*) FROM dad_voice_clip WHERE family_id = '${family_id}' AND is_active = true AND version = 3")"
  photo_count="$(local_psql -Atc "SELECT COUNT(*) FROM dad_photo_asset WHERE family_id = '${family_id}' AND is_active = true")"
  avatar_count="$(local_psql -Atc "SELECT COUNT(*) FROM dad_photo_asset WHERE family_id = '${family_id}' AND is_active = true AND scene = 'avatar'")"
  celebration_count="$(local_psql -Atc "SELECT COUNT(*) FROM dad_photo_asset WHERE family_id = '${family_id}' AND is_active = true AND scene = 'pb_celebration'")"

  if [[ "$voice_count" -ne "$EXPECTED_VOICES" ]]; then
    echo "Expected ${EXPECTED_VOICES} active version=3 dad_voice_clip rows, found ${voice_count}." >&2
    exit 1
  fi
  if [[ "$photo_count" -ne "$EXPECTED_PHOTOS" || "$avatar_count" -ne 1 || "$celebration_count" -ne 7 ]]; then
    echo "Expected 8 active dad photos (1 avatar + 7 celebration), found photos=${photo_count} avatar=${avatar_count} celebration=${celebration_count}." >&2
    exit 1
  fi

  local_psql -Atc "
    SELECT json_build_object(
      'sourceFamilyId', '${family_id}',
      'voices', COALESCE((
        SELECT json_agg(json_build_object(
          'id', c.id,
          'mediaId', c.media_id,
          'scene', c.scene,
          'durationMs', c.duration_ms,
          'source', c.source,
          'transcript', c.transcript,
          'isActive', c.is_active,
          'version', c.version,
          'storageKey', m.storage_key,
          'mediaType', m.media_type,
          'byteSize', m.byte_size,
          'owner', m.owner,
          'purpose', m.purpose,
          'status', m.status
        ) ORDER BY c.scene, c.id)
        FROM dad_voice_clip c
        JOIN media_asset m ON m.id = c.media_id
        WHERE c.family_id = '${family_id}' AND c.is_active = true AND c.version = 3
      ), '[]'::json),
      'photos', COALESCE((
        SELECT json_agg(json_build_object(
          'id', p.id,
          'mediaId', p.media_id,
          'scene', p.scene,
          'expression', p.expression,
          'displayOrder', p.display_order,
          'isActive', p.is_active,
          'version', p.version,
          'storageKey', m.storage_key,
          'mediaType', m.media_type,
          'byteSize', m.byte_size,
          'durationMs', m.duration_ms,
          'owner', m.owner,
          'purpose', m.purpose,
          'status', m.status
        ) ORDER BY p.scene, p.display_order, p.id)
        FROM dad_photo_asset p
        JOIN media_asset m ON m.id = p.media_id
        WHERE p.family_id = '${family_id}' AND p.is_active = true
      ), '[]'::json)
    )
  " > "$BUNDLE_DIR/manifest.json"

  python3 - "$BUNDLE_DIR" <<'PY'
import hashlib, json, os, sys
bundle = sys.argv[1]
with open(os.path.join(bundle, "manifest.json"), encoding="utf-8") as fh:
    manifest = json.load(fh)
files = []
for group in ("voices", "photos"):
    for item in manifest[group]:
        files.append(item)
manifest["files"] = files
with open(os.path.join(bundle, "manifest.json"), "w", encoding="utf-8") as fh:
    json.dump(manifest, fh, ensure_ascii=False, indent=2)
    fh.write("\n")
print(f"exported voices={len(manifest['voices'])} photos={len(manifest['photos'])}")
PY

  python3 - "$BUNDLE_DIR" <<'PY' > "$BUNDLE_DIR/storage-keys.txt"
import json, os, sys
bundle = sys.argv[1]
with open(os.path.join(bundle, "manifest.json"), encoding="utf-8") as fh:
    manifest = json.load(fh)
for item in manifest["files"]:
    print(item["storageKey"])
PY

  while IFS= read -r storage_key; do
    [[ -n "$storage_key" ]] || continue
    dest="$BUNDLE_DIR/media/${storage_key}"
    copy_local_media "$storage_key" "$dest"
    if [[ ! -s "$dest" ]]; then
      echo "Missing or empty media file for $storage_key" >&2
      exit 1
    fi
  done < "$BUNDLE_DIR/storage-keys.txt"

  python3 - "$BUNDLE_DIR" <<'PY'
import hashlib, json, os, sys
bundle = sys.argv[1]
with open(os.path.join(bundle, "manifest.json"), encoding="utf-8") as fh:
    manifest = json.load(fh)
checksums = {}
for item in manifest["files"]:
    path = os.path.join(bundle, "media", item["storageKey"])
    digest = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            digest.update(chunk)
    checksums[item["storageKey"]] = digest.hexdigest()
    item["sha256"] = digest.hexdigest()
manifest["sha256"] = checksums
with open(os.path.join(bundle, "manifest.json"), "w", encoding="utf-8") as fh:
    json.dump(manifest, fh, ensure_ascii=False, indent=2)
    fh.write("\n")
print("wrote checksums for", len(checksums), "media files")
PY

  echo "Export complete: $BUNDLE_DIR"
}

hmac_ticket() {
  local media_id="$1"
  local principal_id="$2"
  local kind="$3"
  local exp="$4"
  local payload="${media_id}.${principal_id}.${kind}.${exp}"
  local sig
  sig="$(printf '%s' "$payload" | openssl dgst -sha256 -hmac "$DADDYCOACH_MEDIA_HMAC_SECRET" | awk '{print $NF}')"
  printf '%s.%s' "$payload" "$sig"
}

verify_imported_assets() {
  local prod_family="$1"
  local voice_count photo_count placeholder_count
  voice_count="$(prod_psql -Atc "SELECT COUNT(*) FROM dad_voice_clip WHERE family_id = '${prod_family}' AND is_active = true AND version = 3")"
  photo_count="$(prod_psql -Atc "SELECT COUNT(*) FROM dad_photo_asset WHERE family_id = '${prod_family}' AND is_active = true")"
  placeholder_count="$(prod_psql -Atc "SELECT COUNT(*) FROM dad_voice_clip WHERE family_id = '${prod_family}' AND is_active = true AND version <> 3")"
  echo "Prod counts: version3_voices=${voice_count} active_photos=${photo_count} placeholder_voices=${placeholder_count}"
  if [[ "$voice_count" -ne "$EXPECTED_VOICES" || "$photo_count" -ne "$EXPECTED_PHOTOS" ]]; then
    echo "Post-import row counts do not match the exported dad assets." >&2
    exit 1
  fi

  python3 - "$BUNDLE_DIR" "$prod_family" <<'PY' > /tmp/daddycoach-prod-verify-keys.txt
import json, os, sys
bundle, family = sys.argv[1], sys.argv[2]
with open(os.path.join(bundle, "manifest.json"), encoding="utf-8") as fh:
    manifest = json.load(fh)
for item in manifest["files"]:
    media_id = item["mediaId"]
    print(f"{media_id}\t{family}/{media_id}\t{item['sha256']}")
PY

  local session_id session_token csrf_token
  session_id="$(python3 - <<'PY'
import secrets
alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
print("".join(secrets.choice(alphabet) for _ in range(26)))
PY
)"
  session_token="$(openssl rand -hex 32)"
  csrf_token="$(openssl rand -hex 24)"
  prod_psql -c "
    INSERT INTO dad_session (id, family_id, token_digest, csrf_digest, expires_at)
    VALUES (
      '${session_id}',
      '${prod_family}',
      encode(sha256(convert_to('${session_token}', 'UTF8')), 'hex'),
      encode(sha256(convert_to('${csrf_token}', 'UTF8')), 'hex'),
      now() + interval '10 minutes'
    )
  " >/dev/null

  while IFS=$'\t' read -r media_id storage_key expected_sha; do
    local tmp actual
    tmp="$(mktemp)"
    docker cp "daddycoach-prod-server:/var/lib/daddycoach/media/${storage_key}" "$tmp"
    actual="$(sha256_file "$tmp")"
    rm -f "$tmp"
    if [[ "$actual" != "$expected_sha" ]]; then
      echo "SHA-256 mismatch for $storage_key: $actual != $expected_sha" >&2
      exit 1
    fi

    local exp ticket url code range_code
    exp="$(( $(date +%s) + 240 ))"
    ticket="$(hmac_ticket "$media_id" "$session_id" "DAD" "$exp")"
    url="${VERIFY_BASE_URL%/}/api/v1/media/${media_id}/content?ticket=${ticket}"
    code="$(curl -sS -o /dev/null -w '%{http_code}' "$url")"
    range_code="$(curl -sS -o /dev/null -w '%{http_code}' -H 'Range: bytes=0-1' "$url")"
    if [[ "$code" != "200" || "$range_code" != "206" ]]; then
      echo "Playback check failed for $media_id: GET=$code Range=$range_code" >&2
      exit 1
    fi
  done < /tmp/daddycoach-prod-verify-keys.txt
  prod_psql -c "UPDATE dad_session SET revoked_at = now() WHERE id = '${session_id}'" >/dev/null
  rm -f /tmp/daddycoach-prod-verify-keys.txt
}

import_assets() {
  require_non_root
  ENV_FILE="${DADDYCOACH_ENV_FILE:-$SCRIPT_DIR/.env.prod}"
  require_readable_env "$ENV_FILE"
  enforce_env_permissions "$ENV_FILE"
  load_env_file "$ENV_FILE"
  require_docker_access

  if [[ ! -f "$BUNDLE_DIR/manifest.json" ]]; then
    echo "Bundle manifest missing: $BUNDLE_DIR/manifest.json" >&2
    exit 1
  fi

  local prod_family prod_child source_family
  prod_family="$(prod_psql -Atc "SELECT id FROM family ORDER BY created_at LIMIT 1")"
  prod_child="$(prod_psql -Atc "SELECT id FROM child_profile WHERE family_id = '${prod_family}' LIMIT 1")"
  source_family="$(json_get "$BUNDLE_DIR/manifest.json" sourceFamilyId)"
  if [[ -z "$prod_family" || -z "$prod_child" ]]; then
    echo "Production family/profile is not initialized yet. Boot the stack once before importing assets." >&2
    exit 1
  fi

  echo "Mapping source family $source_family -> production family $prod_family"
  python3 - "$BUNDLE_DIR/manifest.json" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as fh:
    manifest = json.load(fh)
print(f"bundle voices={len(manifest['voices'])} photos={len(manifest['photos'])}")
for voice in manifest["voices"]:
    print(f"voice {voice['scene']} version={voice['version']} media={voice['mediaId']}")
for photo in manifest["photos"]:
    print(f"photo {photo['scene']} order={photo['displayOrder']} media={photo['mediaId']}")
PY

  if [[ "$DRY_RUN" -eq 1 ]]; then
    echo "Dry-run only. No production rows or media files were changed."
    return
  fi

  BACKUP_DIR="${BACKUP_DIR:-/opt/daddycoach/backups}"
  mkdir -p "$BACKUP_DIR"
  local pre_dump="$BACKUP_DIR/daddycoach-pre-asset-import-$(shanghai_now).dump"
  docker exec daddycoach-prod-postgres \
    pg_dump -Fc -U "$POSTGRES_USER" -d "$POSTGRES_DB" > "$pre_dump"
  if [[ ! -s "$pre_dump" ]]; then
    echo "Pre-import backup is empty: $pre_dump" >&2
    exit 1
  fi
  echo "Pre-import backup: $pre_dump"

  python3 - "$BUNDLE_DIR" "$prod_family" "$prod_child" <<'PY' > /tmp/daddycoach-asset-import.sql
import json, os, sys

bundle, family_id, child_id = sys.argv[1], sys.argv[2], sys.argv[3]

def q(value):
    if value is None:
        return "NULL"
    return "'" + str(value).replace("'", "''") + "'"

with open(os.path.join(bundle, "manifest.json"), encoding="utf-8") as fh:
    manifest = json.load(fh)

print("BEGIN;")
print("UPDATE family SET dad_avatar_id = NULL WHERE id = %s;" % q(family_id))

for item in manifest["files"]:
    media_id = item["mediaId"]
    storage_key = f"{family_id}/{media_id}"
    print(
        "INSERT INTO media_asset (id, family_id, child_id, storage_key, media_type, byte_size, duration_ms, owner, purpose, status) "
        "VALUES ({id}, {family}, NULL, {storage}, {mime}, {size}, {duration}, {owner}, {purpose}, 'ready') "
        "ON CONFLICT (id) DO UPDATE SET family_id = EXCLUDED.family_id, storage_key = EXCLUDED.storage_key, "
        "media_type = EXCLUDED.media_type, byte_size = EXCLUDED.byte_size, status = 'ready', deleted_at = NULL, updated_at = now();".format(
            id=q(media_id),
            family=q(family_id),
            storage=q(storage_key),
            mime=q(item["mediaType"]),
            size=int(item["byteSize"]),
            duration="NULL" if item.get("durationMs") in (None, "") else int(item.get("durationMs")),
            owner=q(item.get("owner") or "dad"),
            purpose=q(item["purpose"]),
        )
    )

for voice in manifest["voices"]:
    # Keep placeholder slots (version <> 3). Upsert each real clip by exported id + family.
    # A scene may contain multiple version=3 clips (for example 3 checkin + 3 pb).
    print(
        """
DO $$
DECLARE
  existing_id varchar(26);
BEGIN
  SELECT id INTO existing_id
  FROM dad_voice_clip
  WHERE id = {id} AND family_id = {family}
  LIMIT 1;
  IF existing_id IS NULL THEN
    INSERT INTO dad_voice_clip (id, family_id, media_id, scene, duration_ms, source, transcript, is_active, version)
    VALUES ({id}, {family}, {media}, {scene}, {duration}, 'recorded', {transcript}, true, 3);
  ELSE
    UPDATE dad_voice_clip
    SET media_id = {media}, scene = {scene}, duration_ms = {duration}, transcript = {transcript}, is_active = true, version = 3, updated_at = now()
    WHERE id = existing_id AND family_id = {family};
  END IF;
END $$;
""".format(
            family=q(family_id),
            scene=q(voice["scene"]),
            id=q(voice["id"]),
            media=q(voice["mediaId"]),
            duration=int(voice["durationMs"]),
            transcript=q(voice.get("transcript")),
        )
    )

avatar_id = None
for photo in manifest["photos"]:
    if photo["scene"] == "avatar":
        avatar_id = photo["id"]
    print(
        "INSERT INTO dad_photo_asset (id, family_id, media_id, scene, expression, display_order, is_active, version) "
        "VALUES ({id}, {family}, {media}, {scene}, {expression}, {order}, true, {version}) "
        "ON CONFLICT (id) DO UPDATE SET family_id = EXCLUDED.family_id, media_id = EXCLUDED.media_id, "
        "scene = EXCLUDED.scene, expression = EXCLUDED.expression, display_order = EXCLUDED.display_order, "
        "is_active = true, version = EXCLUDED.version, updated_at = now();".format(
            id=q(photo["id"]),
            family=q(family_id),
            media=q(photo["mediaId"]),
            scene=q(photo["scene"]),
            expression=q(photo.get("expression")),
            order=int(photo.get("displayOrder") or 0),
            version=int(photo.get("version") or 1),
        )
    )

celebration_ids = [p["id"] for p in manifest["photos"] if p["scene"] == "pb_celebration"]
print(
    "UPDATE family SET dad_avatar_id = {avatar}, dad_photo_ids = {photos}::jsonb, settings_version = settings_version + 1, updated_at = now() WHERE id = {family};".format(
        avatar=q(avatar_id),
        photos=q(json.dumps(celebration_ids)),
        family=q(family_id),
    )
)

# Point each scene at the imported real clip while leaving placeholder clip rows untouched.
print(
    """
UPDATE family
SET encouragement_clip_ids_by_scene = COALESCE((
  SELECT jsonb_object_agg(scene, ids)
  FROM (
    SELECT scene, jsonb_agg(id ORDER BY version DESC, updated_at DESC) AS ids
    FROM dad_voice_clip
    WHERE family_id = {family} AND is_active = true
    GROUP BY scene
  ) s
), '{{}}'::jsonb),
updated_at = now()
WHERE id = {family};
""".format(family=q(family_id))
)
print("COMMIT;")
PY

  python3 - "$BUNDLE_DIR" "$prod_family" <<'PY' > /tmp/daddycoach-asset-copy-keys.txt
import json, os, sys
bundle, family = sys.argv[1], sys.argv[2]
with open(os.path.join(bundle, "manifest.json"), encoding="utf-8") as fh:
    manifest = json.load(fh)
for item in manifest["files"]:
    print(f"{item['storageKey']}\t{family}/{item['mediaId']}\t{item['mediaId']}")
PY

  while IFS=$'\t' read -r source_key dest_key media_id; do
    copy_prod_media "$BUNDLE_DIR/media/${source_key}" "$dest_key"
  done < /tmp/daddycoach-asset-copy-keys.txt

  prod_psql < /tmp/daddycoach-asset-import.sql
  rm -f /tmp/daddycoach-asset-import.sql /tmp/daddycoach-asset-copy-keys.txt

  verify_imported_assets "$prod_family"
  echo "Imported real dad voices and photos onto production family $prod_family"
}

if [[ "$ACTION" == "export" ]]; then
  if [[ "$DRY_RUN" -eq 1 ]]; then
    echo "Dry-run export is not supported; export only writes a local bundle directory." >&2
    exit 1
  fi
  export_assets
else
  import_assets
fi
