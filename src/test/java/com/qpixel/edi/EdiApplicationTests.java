package com.qpixel.edi;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@org.springframework.test.context.TestPropertySource(properties={
 "app.auth.jwt-secret=dGVzdC1vbmx5LWp3dC1zaWduaW5nLWtleS0zMi1ieXRlcy1taW5pbXVt",
 "spring.datasource.url=jdbc:h2:mem:edi-context;DB_CLOSE_DELAY=-1",
 "spring.datasource.driver-class-name=org.h2.Driver", "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
 "spring.sql.init.mode=never", "spring.jpa.hibernate.ddl-auto=create-drop", "spring.session.jdbc.initialize-schema=always",
 "app.jobs.enabled=false", "app.security.local-password=test-only-password-123456"
})
class EdiApplicationTests {

	@Test
	void contextLoads() {
	}

}
