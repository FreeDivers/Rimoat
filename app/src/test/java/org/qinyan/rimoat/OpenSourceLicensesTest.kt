package org.qinyan.rimoat

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.qinyan.rimoat.data.OpenSourceLicenseCatalog
import org.qinyan.rimoat.ui.screens.licenseCoordinateDisplay

class OpenSourceLicensesTest {
    private fun catalog() = Json { ignoreUnknownKeys = true }.decodeFromString<OpenSourceLicenseCatalog>(
        File("src/main/assets/open_source_licenses.json").readText()
    )

    @Test fun missingReferencedDocumentFailsDuringLoading() {
        val complete = catalog()
        assertSame(complete, complete.validateDocuments())
        val missing = complete.libraries.first().documents.first()
        val result = runCatching { complete.copy(documents = complete.documents - missing).validateDocuments() }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun coordinateAddsBreaksOnlyAfterColonsAndPreservesVersion() {
        val coordinate = "org.example:library:1.2.3-beta01"
        assertEquals("org.example:\u200Blibrary:\u200B1.2.3-beta01", licenseCoordinateDisplay(coordinate))
    }

    @Test fun everyLibraryHasUniqueIdentityAndReadableBundledTerms() {
        val catalog = catalog()
        assertTrue(catalog.libraries.isNotEmpty())
        assertEquals(catalog.libraries.size, catalog.libraries.map { it.id }.toSet().size)
        catalog.libraries.forEach { library ->
            assertTrue(library.name.isNotBlank())
            assertTrue(library.version.isNotBlank())
            assertTrue(library.documents.isNotEmpty())
            library.documents.forEach { id ->
                assertTrue("Missing terms for ${library.id}", catalog.documents[id].orEmpty().length > 500)
            }
        }
    }

    @Test fun usbNoticePreservesCopyrightAndDebugToolsAreMarked() {
        val catalog = catalog()
        val usb = catalog.libraries.single { it.id.startsWith("com.github.mik3y:usb-serial-for-android:") }
        assertEquals("MIT", usb.license)
        assertTrue(usb.documents.any { catalog.documents.getValue(it).contains("Copyright (c) 2013 Mike Wakerly") })
        assertTrue(catalog.libraries.single { it.id.startsWith("androidx.compose.ui:ui-tooling-android:") }.debugOnly)
        assertFalse(catalog.libraries.single { it.id.startsWith("androidx.glance:glance-appwidget:") }.debugOnly)
    }

    @Test fun catalogCoversCurrentPackagedDependenciesAndProtocolReferences() {
        val catalog = catalog()
        val byId = catalog.libraries.associateBy { it.id }
        assertTrue(byId.containsKey("androidx.navigation3:navigation3-runtime-android:1.2.2"))
        assertTrue(byId.containsKey("androidx.navigation3:navigation3-ui-android:1.2.2"))
        assertTrue(byId.containsKey("androidx.appcompat:appcompat:1.7.1"))
        assertTrue(catalog.libraries.none { it.id.startsWith("androidx.compose.material:material-android:") })

        val ysIrtm = byId.getValue("reference:mcauser/micropython-ys-irtm")
        assertEquals("MIT", ysIrtm.license)
        assertTrue(ysIrtm.documents.any { catalog.documents.getValue(it).contains("Mike Causer") })

        val irToy = byId.getValue("reference:DangerousPrototypes/USB_IR_Toy")
        assertEquals("CC-BY-SA-3.0", irToy.license)
        assertTrue(irToy.documents.any { catalog.documents.getValue(it).contains("Ian Lesnet") })

        val pyIrToy = byId.getValue("reference:crleblanc/PyIrToy")
        assertEquals("CC-BY-SA-3.0", pyIrToy.license)
        assertTrue(pyIrToy.documents.any { catalog.documents.getValue(it).contains("Chris LeBlanc") })
    }
}
