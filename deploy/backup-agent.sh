#!/bin/sh
# Backup sidecar: auth-service writes $BACKUP_DIR/requests/<name>.req (POST /api/admin/backup);
# this loop runs pg_dump into $BACKUP_DIR/<name>.dump and leaves <name>.done or <name>.err next to the request.
mkdir -p "$BACKUP_DIR/requests"
touch /tmp/backup-agent.alive
while true; do
  for req in "$BACKUP_DIR"/requests/*.req; do
    [ -f "$req" ] || continue
    name=$(basename "$req" .req)
    if pg_dump --format=custom --file="$BACKUP_DIR/$name.dump.part" 2>"$BACKUP_DIR/requests/$name.log"; then
      mv "$BACKUP_DIR/$name.dump.part" "$BACKUP_DIR/$name.dump"
      mv "$req" "$BACKUP_DIR/requests/$name.done"
    else
      rm -f "$BACKUP_DIR/$name.dump.part"
      mv "$req" "$BACKUP_DIR/requests/$name.err"
    fi
  done
  touch /tmp/backup-agent.alive
  sleep 2
done
