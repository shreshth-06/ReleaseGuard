package com.releaseguard.core.requirement;

import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.core.requirement.RequirementHints.Hint;
import com.releaseguard.core.requirement.Requirements.Criterion;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class RequirementHintsTest {

    private static List<Hint> hints(String description, String... criteria) {
        return RequirementHints.find("Checkout discount", description, IntStream.range(0, criteria.length)
                .mapToObj(i -> new Criterion(UUID.randomUUID(), "AC-0" + (i + 1), criteria[i])).toList());
    }

    @ParameterizedTest
    @CsvSource({"The total is updated quickly., VAGUE, false", "The form works as expected for everyone., VAGUE, false", "The page is User-Friendly on phones., VAGUE, false",
            "The shopper may see a message., OPEN_WORDING, false", "The limit is TBD for now., UNFINISHED, true", "The limit is ??? dollars at most., UNFINISHED, true", "Discount works., TOO_SHORT, false"})
    void unclearOrMissingTextIsNamedAtItsCriterion(String criterion, String code, boolean blocking) {
        assertThat(hints("The shopper enters a coupon.", criterion)).singleElement()
                .satisfies(h -> assertThat(h.at() + h.code() + h.blocking()).isEqualTo("AC-01" + code + blocking));
    }

    @Test
    void repeatedCriteriaAndUnclearDescriptionsAreFound() {
        assertThat(hints("It should load fast, etc.", "The total shows $90.00.", "the total shows  $90.00")).extracting(h -> h.at() + " " + h.code())
                .containsExactly("description VAGUE", "AC-02 REPEATED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"The total shows $90.00 after SAVE10 is applied.", "A wrong password shows an error above the form.", "A todo list with one item is shown.",
            "The offer ends on 31 May 2026.", "The correct password opens the list of products.", "The page opens within 2 seconds."})
    void clearTextGetsNoHint(String criterion) {
        assertThat(hints("The shopper enters a coupon.", criterion)).isEmpty();
    }
}
