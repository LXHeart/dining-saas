package com.dining.saas;
import org.springframework.boot.test.context.SpringBootTest;
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w1b-enabled=true","dining.opening.writer-w1c-enabled=false"})
class OpeningWriterW1cPlatformStaffOnlyTest extends OpeningWriterW1cPlatformCases {}
