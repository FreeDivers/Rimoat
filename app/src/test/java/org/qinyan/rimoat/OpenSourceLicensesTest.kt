package org.qinyan.rimoat

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.qinyan.rimoat.data.OpenSourceLicenseCatalog
import org.qinyan.rimoat.ui.screens.PROJECT_LICENSE_ID
import org.qinyan.rimoat.ui.screens.licenseCoordinateDisplay

class OpenSourceLicensesTest {
    private fun catalogFile() = listOf(
        File("src/main/assets/open_source_licenses.json"),
        File("app/src/main/assets/open_source_licenses.json")
    ).first { it.isFile }

    private fun rootLicenseFile() = listOf(
        File("../LICENSE"),
        File("LICENSE")
    ).first { it.isFile }

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun catalog() = Json { ignoreUnknownKeys = true }.decodeFromString<OpenSourceLicenseCatalog>(
        catalogFile().readText()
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

        val openIrdb = byId.getValue("catalog:Lucaslhm/Flipper-IRDB")
        assertEquals("CC0-1.0", openIrdb.license)
        assertTrue(openIrdb.version.contains("post-2319685"))
        assertTrue(openIrdb.documents.any { catalog.documents.getValue(it).contains("CC0 1.0 Universal") })

        val lircRemotes = byId.getValue("catalog:lirc/lirc-remotes")
        assertEquals("GPL-2.0-or-later", lircRemotes.license)
        assertTrue(lircRemotes.documents.any {
            val doc = catalog.documents.getValue(it)
            doc.contains("lirc-remotes") && doc.contains("GNU GENERAL PUBLIC LICENSE") && doc.contains("Version 2, June 1991")
        })

        val smartIr = byId.getValue("catalog:smartHomeHub/SmartIR")
        assertEquals("MIT", smartIr.license)
        assertTrue(smartIr.documents.any { catalog.documents.getValue(it).contains("Copyright (c) 2019 Vassilis Panos") })

        val smartIrFork = byId.getValue("catalog:litinoveweedle/SmartIR")
        assertEquals("MIT", smartIrFork.license)
        assertTrue(smartIrFork.documents.any { catalog.documents.getValue(it).contains("Li Tin O've Weedle") })

        val girrLib = byId.getValue("catalog:bengtmartensson/GirrLib")
        assertEquals("CC0-1.0", girrLib.license)
        assertTrue(girrLib.documents.any {
            val doc = catalog.documents.getValue(it)
            doc.contains("Bengt Martensson") && doc.contains("CC0 1.0 Universal")
        })
    }

    @Test fun rootLicenseAndProjectCatalogEntryUseCompleteGpl3Terms() {
        val rawRootLicense = rootLicenseFile().readText(Charsets.UTF_8).replace("\r\n", "\n")
        val lines = rawRootLicense.lines().let { if (it.lastOrNull() == "") it.dropLast(1) else it }
        assertEquals(674, lines.size)
        assertEquals("GNU GENERAL PUBLIC LICENSE", lines[0].trim())
        assertEquals("Version 3, 29 June 2007", lines[1].trim())
        assertTrue(rawRootLicense.contains("END OF TERMS AND CONDITIONS"))
        assertTrue(rawRootLicense.contains("How to Apply These Terms to Your New Programs"))
        assertEquals(
            "3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986",
            sha256Hex(rawRootLicense)
        )

        val catalog = catalog()
        val project = catalog.libraries.single { it.id == PROJECT_LICENSE_ID }
        assertEquals("Rimoat", project.name)
        assertEquals("GPL-3.0-or-later", project.license)
        assertFalse(project.debugOnly)
        val bundledText = catalog.documents.getValue(project.documents.single())
        assertEquals(rawRootLicense.trimEnd('\n'), bundledText)
    }

    @Test fun allCatalogEntriesComplyWithGpl3AndApache2CompatibilityWhitelist() {
        val allowedCodeLicenses = setOf(
            "CC0-1.0",
            "Public Domain",
            "Unlicense",
            "0BSD",
            "MIT",
            "BSD-2-Clause",
            "BSD-3-Clause",
            "ISC",
            "Apache-2.0",
            "EPL-2.0",
            "LGPL-2.1-only",
            "LGPL-2.1-or-later",
            "LGPL-3.0",
            "LGPL-3.0-only",
            "LGPL-3.0-or-later",
            "GPL-2.0-or-later",
            "GPL-3.0",
            "GPL-3.0-only",
            "GPL-3.0-or-later"
        )
        val allowedReferenceLicenses = setOf(
            "CC-BY-3.0",
            "CC-BY-4.0",
            "CC-BY-SA-3.0",
            "CC-BY-SA-4.0"
        )
        val allowedAll = allowedCodeLicenses + allowedReferenceLicenses

        val catalog = catalog()
        catalog.libraries.forEach { entry ->
            assertNotEquals("GPL-2.0-only is incompatible with Apache-2.0: ${entry.id}", "GPL-2.0-only", entry.license)
            assertNotEquals("Ambiguous bare GPL-2.0 is disallowed: ${entry.id}", "GPL-2.0", entry.license)
            assertFalse("probonopd/irdb custom terms are disallowed: ${entry.id}", entry.id.contains("probonopd/irdb", ignoreCase = true))
            assertTrue("Unapproved license ${entry.license} on ${entry.id}", entry.license in allowedAll)
            if (entry.license == "LGPL-2.1-only") {
                val combinedDocs = entry.documents.joinToString("\n") { catalog.documents.getValue(it) }
                assertTrue(
                    "LGPL-2.1-only entry ${entry.id} must bundle full LGPL 2.1 text",
                    combinedDocs.contains("GNU LESSER GENERAL PUBLIC LICENSE") &&
                        combinedDocs.contains("Version 2.1, February 1999")
                )
                assertTrue(
                    "LGPL-2.1-only entry ${entry.id} must document Section 3 GPL-3.0 compatibility",
                    combinedDocs.contains("Section 3", ignoreCase = true) &&
                        combinedDocs.contains("GPL-3.0", ignoreCase = true)
                )
            }
            if (entry.license in allowedReferenceLicenses) {
                assertTrue(
                    "Documentation/reference license ${entry.license} cannot be used on Maven code artifact ${entry.id}",
                    entry.id.startsWith("reference:") || entry.id.startsWith("doc:")
                )
            }
        }

        val irRemote = catalog.libraries.single { it.id == "reference:crankyoldgit/IRremoteESP8266" }
        assertEquals("2.9.0", irRemote.version)
        assertEquals("LGPL-2.1-only", irRemote.license)
        val irRemoteDoc = irRemote.documents.joinToString("\n") { catalog.documents.getValue(it) }
        assertTrue(irRemoteDoc.contains("Section 3"))
        assertTrue(irRemoteDoc.contains("GPL-3.0-or-later"))
        assertTrue(irRemoteDoc.contains("Version 2.1, February 1999"))

        val rawJson = Json.parseToJsonElement(catalogFile().readText()).jsonObject
        val standardRegistry = rawJson.getValue("standardLicenses").jsonObject
        for (required in listOf(
            "GPL-3.0",
            "GPL-3.0-or-later",
            "GPL-3.0-only",
            "LGPL-2.1-only",
            "LGPL-2.1-or-later",
            "LGPL-3.0",
            "LGPL-3.0-or-later",
            "GPL-2.0-or-later",
            "CC0-1.0"
        )) {
            val spec = standardRegistry.getValue(required).jsonObject
            assertTrue(spec.getValue("url").jsonPrimitive.content.startsWith("https://"))
            val hashes = spec.getValue("documentSha256").jsonArray
            assertTrue(hashes.isNotEmpty())
            hashes.forEach { h -> assertEquals(64, h.jsonPrimitive.content.length) }
        }
    }
}
