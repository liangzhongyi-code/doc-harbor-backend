package com.docharbor;

import com.docharbor.core.ApiException;
import com.docharbor.core.DomainRules;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class DomainRulesTest {
    private final ObjectMapper mapper = new ObjectMapper();
    @Test void L05_rejectsDoubleAndMissingParents() {
        assertThrows(ApiException.class, () -> DomainRules.validateParent("p", "r"));
        assertThrows(ApiException.class, () -> DomainRules.validateParent(null, null));
        assertDoesNotThrow(() -> DomainRules.validateParent("p", null));
        assertDoesNotThrow(() -> DomainRules.validateParent(null, "r"));
    }
    @Test void V09_cannotLieAboutDraftBase() {
        assertThrows(ApiException.class, () -> DomainRules.validatePublish("A", "B", "B"));
        assertThrows(ApiException.class, () -> DomainRules.validatePublish("A", "A", "B"));
        assertDoesNotThrow(() -> DomainRules.validatePublish(null, null, null));
    }
    @Test void B06_staleRevisionIsRejected() { assertThrows(ApiException.class, () -> DomainRules.validateRevision(2, 3)); }
    @Test void A03_onlyExplicitHttpsOriginsWithoutSecrets() {
        Set<String> origins = Set.of("https://api.example.test");
        for (String url : new String[]{"http://api.example.test", "https://evil.test", "https://user:pass@api.example.test", "https://api.example.test/?token=secret", "https://api.example.test/#access_token=x", "https://api.example.test/\n"}) {
            assertThrows(ApiException.class, () -> DomainRules.apiUrl(url, origins), url);
        }
        assertEquals("https://api.example.test/#/project/1", DomainRules.apiUrl("https://api.example.test/#/project/1", origins));
    }
    @Test void B08_canonicalHashIgnoresObjectKeyOrder() throws Exception {
        assertEquals(DomainRules.canonical(mapper.readTree("{\"b\":2,\"a\":1}")), DomainRules.canonical(mapper.readTree("{\"a\":1,\"b\":2}")));
    }
}
