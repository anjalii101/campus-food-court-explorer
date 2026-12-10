package com.campusfoodcourt.campus_foodcourt.validation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Audit item F1: one notion of whitespace for validation, services and the database. */
class InputTextTest {

    @Test
    void nullAndEmptyStayAsTheyAre() {
        assertThat(InputText.strip(null)).isNull();
        assertThat(InputText.strip("")).isEmpty();
    }

    /** Ideographic space, no-break spaces, em space, NEL, line/paragraph separators, ASCII whitespace. */
    @ParameterizedTest
    @ValueSource(strings = {"　", " ", " ", " ", " ", "\u0085", " ", " ",
            " ", " ", " \t", "　   "})
    void whitespaceOnlyBecomesEmpty(String value) {
        assertThat(InputText.strip(value)).isEmpty();
    }

    @Test
    void removesOnlyLeadingAndTrailingWhitespace() {
        assertThat(InputText.strip("　  Chai Corner  \u0085")).isEqualTo("Chai Corner");
    }

    @Test
    void keepsCharactersOutsideTheBasicPlaneIntact() {
        assertThat(InputText.strip("　🍵 Tea 🍵 ")).isEqualTo("🍵 Tea 🍵");
    }

    /**
     * Every character any of the layers treats as whitespace is removed, so a non-empty result is non-blank for
     * {@code String.isBlank()} and is not changed again by {@code String.strip()}.
     */
    @Test
    void agreesWithEveryJavaNotionOfWhitespace() {
        for (int cp = 0; cp <= 0xFFFF; cp++) {
            if (Character.isSurrogate((char) cp)) {
                continue;
            }
            String single = Character.toString(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                assertThat(InputText.strip(single)).as("U+%04X", cp).isEmpty();
            }
            String padded = single + "x" + single;
            String stripped = InputText.strip(padded);
            assertThat(stripped.strip()).as("U+%04X", cp).isEqualTo(stripped);
            assertThat(stripped.isBlank()).as("U+%04X", cp).isFalse();
        }
    }
}
