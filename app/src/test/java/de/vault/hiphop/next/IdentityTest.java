package de.vault.hiphop.next;

import static org.junit.Assert.*;
import org.junit.Test;

public final class IdentityTest {
    @Test public void normalizesUnicodeAndPunctuation() {
        assertEquals(Identity.albumKey("Jay‑Z","RÉASONABLE DOUBT"),Identity.albumKey("jay-z","Reasonable Doubt"));
        assertEquals(Identity.albumKey("Mobb Deep","The Infamous…"),Identity.albumKey("mobb deep","the infamous"));
        assertNotEquals(Identity.albumKey("Wu-Tang Clan","Forever"),Identity.albumKey("Drake","Forever"));
    }

    @Test public void editionsAndWishlistRemainSeparate() {
        String cd=Identity.editionKey("Artist","Album","CD","",false);
        assertEquals(cd,Identity.editionKey("artist","album","Compact Disc","",false));
        assertNotEquals(cd,Identity.editionKey("Artist","Album","Vinyl","",false));
        assertNotEquals(cd,Identity.editionKey("Artist","Album","CD","Japan",false));
        assertNotEquals(cd,Identity.editionKey("Artist","Album","CD","",true));
    }
}
