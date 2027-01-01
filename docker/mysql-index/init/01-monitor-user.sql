-- 인덱스 실험 DB 관측용 읽기 전용 계정. mysqld-exporter 와 Grafana MySQL 데이터소스가 같이 쓴다.
-- 로컬 전용 값이다. 볼륨을 새로 만들 때만 자동 실행되므로, 기존 볼륨에는 같은 SQL 을 직접 실행한다.
CREATE USER IF NOT EXISTS 'monitor'@'%' IDENTIFIED BY 'monitor1234' WITH MAX_USER_CONNECTIONS 5;
GRANT SELECT, PROCESS, REPLICATION CLIENT ON *.* TO 'monitor'@'%';
FLUSH PRIVILEGES;
