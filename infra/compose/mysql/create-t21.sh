#!/bin/sh
set -eu

until mysqladmin ping -h mysql -uroot -p"$MYSQL_ROOT_PASSWORD" --silent; do
    sleep 2
done

mysql -h mysql -uroot -p"$MYSQL_ROOT_PASSWORD" <<SQL
CREATE DATABASE IF NOT EXISTS t21_perf
    CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER IF NOT EXISTS 't21'@'%' IDENTIFIED BY '$T21_MYSQL_PASSWORD';
ALTER USER 't21'@'%' IDENTIFIED BY '$T21_MYSQL_PASSWORD';
GRANT ALL PRIVILEGES ON t21_perf.* TO 't21'@'%';
FLUSH PRIVILEGES;
SQL
