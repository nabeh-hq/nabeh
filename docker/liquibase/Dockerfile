# syntax=docker/dockerfile:1
FROM liquibase/liquibase:5.0.3

USER root
RUN lpm update && lpm add mysql --global && lpm add postgresql --global
USER liquibase
