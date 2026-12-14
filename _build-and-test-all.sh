#! /bin/bash

set -e

usage() {
  echo "usage: $0 <variant> [--db-id | --custom-db] [gradle arguments...]" >&2
  exit 1
}

if [ -z "$1" ] || [[ "$1" == --* ]] ; then
  usage
fi

variant=$1
# The variant's dockerCompose configuration, which the --db-id and --custom-db variants share
compose_configuration=$1
shift

db_id=
custom_db=
gradle_args=()

for arg in "$@" ; do
  case "$arg" in
    --db-id) db_id=yes ;;
    --custom-db) custom_db=yes ;;
    *) gradle_args+=("$arg") ;;
  esac
done

if [ -n "$db_id" ] && [ -n "$custom_db" ] ; then
  usage
fi

if [ -n "$db_id" ] ; then
  echo ==== TESTING DB_ID
  variant=${variant}DbId
  # Read by the compose files, which differ only by these variables between variants that share a dockerCompose configuration
  export USE_DB_ID=true
  unset EVENTUATE_DATABASE_SCHEMA
elif [ -n "$custom_db" ] ; then
  variant=${variant}CustomDb
  export EVENTUATE_DATABASE_SCHEMA=custom
fi

# Capitalised without Bash 4's ${variant^}, so that it works with macOS's Bash 3.2
variant_task=test$(echo "${variant:0:1}" | tr '[:lower:]' '[:upper:]')${variant:1}

gradlew() {
  ./gradlew ${gradle_args[@]+"${gradle_args[@]}"} "$@"
}

compose() {
  gradlew "${compose_configuration}Compose$1" "${@:2}"
}

gradlew testClasses --parallel

compose Down -P removeContainers=true

compose Up

if [ -n "$custom_db" ] ; then
  # The job of the variant without --custom-db builds everything else
  gradlew "$variant_task"
else
  gradlew build -x test "$variant_task"
fi

compose Down -P removeContainers=true
