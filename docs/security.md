# Dependency review

CI builds a CycloneDX Maven inventory and runs Trivy against it for high and critical findings. Download the evidence artifact for the scan table and JUnit reports. The scanner reports findings without gating the workflow. The SBOM scan covers Java dependencies only.

The first scan reported 17 findings. The subsequent scan at e17aef2 reported two after updating Tomcat, the Jackson BOM, PostgreSQL JDBC and compression dependencies. Trivy still flagged spring-webmvc 6.2.19 for CVE-2026-47884 and CVE-2026-47890. The scanner lists Spring Framework 7.0.9 for the first issue. Do not independently replace Spring MVC with a different framework major in the Boot 3 application. Plan and retest a coordinated upgrade. No exploitability assessment has been made.

Keep the demonstration behind loopback. The services assume trusted internal producers. Restrict admin keys, broker access and database credentials. Simulation modes and operational replays require the administrator header. Never forward real payment information. Dashboard sample data and simulated inventory resets are intended for a disposable environment.

The 6.2.19 findings above describe the pre-migration SBOM. Boot 4.1.4 now manages Framework 7.0.12. Review both evidence/audit.txt and evidence/image.txt for residual findings. JUnit tests the state rules and storage primitives. Python orchestrates actual Kafka interruption, duplicate and stale events, compensation and recovery. The duplicate count measures excess reservation and payment rows only.

The first 4.1.4 scan resolved the MVC pair but selected older Kafka compression libraries. Retain the previously tested LZ4 1.11.4 and Snappy 1.1.10.12 pins for CVE-2026-106451, CVE-2026-108106 and CVE-2026-93451. The workflow scans the packaged image as well as the Maven inventory.
