package com.dining.saas;
import org.springframework.boot.test.context.SpringBootTest;
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"dining.opening.writer-w1b-enabled=false","dining.opening.writer-w1c-enabled=true"})
class OpeningWriterW1cPlatformTableOnlyTest extends OpeningWriterW1cTablePlatformCases {}
