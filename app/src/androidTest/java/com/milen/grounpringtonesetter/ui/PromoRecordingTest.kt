package com.milen.grounpringtonesetter.ui

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.SystemClock
import android.provider.ContactsContract.RawContacts as Raw
import android.provider.ContactsContract.Data as ContactData
import android.provider.ContactsContract.Contacts as ContactTable
import android.provider.ContactsContract.CommonDataKinds.Phone as PhoneData
import android.provider.ContactsContract.CommonDataKinds.StructuredName as NameData
import android.provider.MediaStore.Audio.Media as AudioMedia
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.*
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import com.milen.grounpringtonesetter.App
import com.milen.grounpringtonesetter.R
import com.milen.grounpringtonesetter.customviews.ui.ads.*
import com.milen.grounpringtonesetter.data.sources.ContactSource
import com.milen.grounpringtonesetter.testing.*
import com.milen.grounpringtonesetter.utils.Telemetry
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.allOf
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Only installed by the isolated promo instrumentation build. Real contacts and group repository. */
class PromoRecordingRunner : AndroidJUnitRunner() {
    override fun newApplication(loader: ClassLoader, name: String, context: Context): Application =
        super.newApplication(loader, PromoRecordingApplication::class.java.name, context)
}

internal class PromoRecordingApplication : App() {
    private val ads = InstrumentationAdsGateway()
    private val billing = InstrumentationBillingGateway()
    private val interstitial = InstrumentationInterstitialAdGateway()
    override fun createAdsGateway() = ads
    override fun createBillingGateway() = billing
    override fun provideInterstitialAdGateway(activity: Activity, placement: String) = interstitial
    override fun createTelemetry(): Telemetry = object : Telemetry {
        override fun trackEvent(eventName: String, params: Map<String, Any>?) = Unit
        override fun trackError(error: Throwable) = android.util.Log.e("PromoRecording", "app error", error).let { Unit }
    }
}

@RunWith(AndroidJUnit4::class)
class PromoRecordingTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val app get() = instrumentation.targetContext.applicationContext as PromoRecordingApplication
    private val pkg get() = app.packageName

    private data class Fixture(val groups: List<String>, val newGroup: String, val names: List<String>, val tone: String)
    private fun fixture(locale: String) = when (locale) {
        "es-ES" -> Fixture(listOf("Amigos", "Familia", "Trabajo"), "Viajes", listOf(
            "Carlos López", "Diego Romero", "Elena Sánchez", "Lucía Martín",
            "Carmen García", "Javier García", "María García", "Pablo Fernández",
            "Alejandro Ruiz", "Isabel Moreno", "Jorge Torres", "Laura Jiménez",
            "Alba Navarro", "Ana Molina", "Sofía Díaz", "Hugo Castro"), "Brisa del mar")
        "it-IT" -> Fixture(listOf("Amici", "Famiglia", "Lavoro"), "Viaggi", listOf(
            "Giulia Romano", "Marco Bianchi", "Sofia Ferrari", "Matteo Marino",
            "Maria Rossi", "Luca Rossi", "Elena Rossi", "Andrea Rossi",
            "Alessandro Conti", "Francesca Ricci", "Giorgio Costa", "Laura Gallo",
            "Ada Moretti", "Alice Bruno", "Chiara Greco", "Paolo Lombardi"), "Sole d'estate")
        "pl-PL" -> Fixture(listOf("Przyjaciele", "Rodzina", "Praca"), "Podróże", listOf(
            "Zofia Wiśniewska", "Michał Wójcik", "Katarzyna Kamińska", "Tomasz Lewandowski",
            "Anna Kowalska", "Piotr Kowalski", "Maria Kowalska", "Jan Kowalski",
            "Magdalena Zielińska", "Adam Szymański", "Jacek Woźniak", "Laura Mazur",
            "Agata Dąbrowska", "Alicja Nowak", "Ola Krawczyk", "Paweł Król"), "Letni poranek")
        else -> error("Unsupported promo locale: $locale")
    }

    private fun pause(ms: Long = 2400) = SystemClock.sleep(ms)
    private fun awaitFile(name: String) {
        val deadline = SystemClock.uptimeMillis() + 45000
        while (!File(app.filesDir, name).exists() && SystemClock.uptimeMillis() < deadline) pause(200)
        check(File(app.filesDir, name).exists()) { "Host handshake missing: $name" }
    }
    private fun marker(name: String) { File(app.filesDir, name).writeText("ok") }
    private fun waitText(name: String) {
        check(device.wait(Until.hasObject(By.text(name)), 12000)) { "Text not visible: $name" }
    }
    private fun showGroup(name: String) {
        if (!device.hasObject(By.text(name))) {
            check(UiScrollable(UiSelector().resourceId("$pkg:id/rwGroupItems")).scrollIntoView(UiSelector().text(name))) {
                "Group not visible: $name"
            }
        }
        waitText(name)
    }
    private fun groupButton(name: String, parent: Int, child: Int) {
        showGroup(name)
        onView(allOf(withId(child), isDescendantOfA(allOf(withId(parent), hasSibling(withText(name)))))).perform(click())
    }

    @Test
    fun recordRealContactJourney() {
        assumeTrue(instrumentation.targetContext.applicationContext is PromoRecordingApplication)
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk", true))
        val locale = requireNotNull(InstrumentationRegistry.getArguments().getString("promoLocale"))
        val f = fixture(locale)
        for (permission in listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS, Manifest.permission.READ_MEDIA_AUDIO)) {
            instrumentation.uiAutomation.grantRuntimePermission(pkg, permission)
        }
        val resolver = app.contentResolver
        // Fresh disposable AVD only. Fail instead of touching any pre-existing contacts.
        resolver.query(Raw.CONTENT_URI, arrayOf(Raw._ID), null, null, null)!!.use { check(it.count == 0) }
        f.names.forEachIndexed { index, displayName ->
            val id = ContentUris.parseId(requireNotNull(resolver.insert(Raw.CONTENT_URI, ContentValues().apply {
                putNull(Raw.ACCOUNT_NAME); putNull(Raw.ACCOUNT_TYPE)
            })))
            resolver.insert(ContactData.CONTENT_URI, ContentValues().apply {
                put(ContactData.RAW_CONTACT_ID, id); put(ContactData.MIMETYPE, NameData.CONTENT_ITEM_TYPE)
                put(NameData.DISPLAY_NAME, displayName)
            })
            resolver.insert(ContactData.CONTENT_URI, ContentValues().apply {
                put(ContactData.RAW_CONTACT_ID, id); put(ContactData.MIMETYPE, PhoneData.CONTENT_ITEM_TYPE)
                put(PhoneData.NUMBER, "+1202555%04d".format(java.util.Locale.US, 100 + index))
                put(PhoneData.TYPE, PhoneData.TYPE_MOBILE)
            })
        }
        val repo = app.provideContactsRepository()
        app.provideContactSourceRepository().selectNewSource(ContactSource.OnDevice)
        runBlocking {
            repo.refreshAllPhoneContacts()
            val people = requireNotNull(repo.allContacts.value).associateBy { it.name }
            check(f.names.all { it in people }) { "Real provider contacts missing: ${people.keys}" }
            f.groups.forEachIndexed { index, title ->
                repo.createGroup(title)
                val group = repo.labelsFlow.value.single { it.groupName == title }
                repo.updateGroupMembers(group, f.names.subList(index * 4, index * 4 + 4).map { people.getValue(it) }, emptyList(), null)
            }
            repo.loadAccountLabels()
            check(f.groups.all { title -> repo.labelsFlow.value.any { it.groupName == title && it.contacts.size == 4 } })
        }
        val toneUri = requireNotNull(resolver.insert(AudioMedia.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(AudioMedia.DISPLAY_NAME, "${f.tone}.wav"); put(AudioMedia.TITLE, f.tone); put(AudioMedia.MIME_TYPE, "audio/wav")
            put(AudioMedia.RELATIVE_PATH, "Ringtones/Promo"); put(AudioMedia.IS_RINGTONE, 1); put(AudioMedia.IS_PENDING, 1)
        }))
        resolver.openOutputStream(toneUri)!!.use { it.write(pcmTestWav(523.25)) }
        check(resolver.update(toneUri, ContentValues().apply { put(AudioMedia.IS_PENDING, 0) }, null, null) == 1)
        File(app.filesDir, "promo-fixtures.txt").writeText("$locale: ${f.names.size} actual provider contacts; ${f.groups.joinToString()} (4 members each)")
        launchMain().use { scenario ->
            scenario.onActivity { assertEquals(locale.substringBefore('-'), it.resources.configuration.locales[0].language) }
            showGroup(f.groups.first())
            pause(1000)
            marker("promo-ready")
            awaitFile("promo-record")
            pause(3500)

            // Demonstrate the real system picker and persisted group ringtone first.
            groupButton(f.groups.first(), R.id.crb_choose_ringtone, R.id.btnMain)
            pause()
            onView(withText(R.string.ringtone_source_system)).perform(click())
            check(device.wait(Until.hasObject(By.res("android", "button1")), 15000))
            pause()
            val selector = By.textContains(f.tone)
            if (!device.hasObject(selector)) {
                check(UiScrollable(UiSelector().scrollable(true)).scrollIntoView(UiSelector().textContains(f.tone)))
            }
            requireNotNull(device.findObject(selector)).click()
            pause(3500)
            requireNotNull(device.findObject(By.res("android", "button1"))).click()
            check(device.wait(Until.hasObject(By.text(app.getString(R.string.everything_set))), 15000))
            pause()
            onView(withText(R.string.ok)).perform(click())
            pause()
            val assigned = repo.labelsFlow.value.single { it.groupName == f.groups.first() }
            assertEquals(4, assigned.contacts.size)
            assigned.contacts.forEach { person ->
                resolver.query(ContentUris.withAppendedId(ContactTable.CONTENT_URI, person.id),
                    arrayOf(ContactTable.CUSTOM_RINGTONE), null, null, null)!!.use {
                    check(it.moveToFirst() && !it.getString(0).isNullOrBlank()) { "Actual contact ringtone not persisted: ${person.name}" }
                }
            }

            // Create a new group through the real UI.
            clickRoundedButton(R.id.btnAddGroup)
            pause()
            onView(allOf(withId(R.id.editTextInput), isDescendantOfA(withId(R.id.civNameInput)))).perform(click())
            pause(700)
            onView(allOf(withId(R.id.editTextInput), isDescendantOfA(withId(R.id.civNameInput))))
                .perform(replaceText(f.newGroup), closeSoftKeyboard())
            pause(1800)
            clickRoundedButton(R.id.crbDone)
            pause(2500)
            showGroup(f.newGroup)
            assertTrue(repo.labelsFlow.value.any { it.groupName == f.newGroup })
            pause()

            groupButton(f.newGroup, R.id.ctcibManageContacts, R.id.imageButton)
            pause()
            onView(allOf(withText(R.string.confirm), isDisplayed())).perform(click())
            pause(2500)
            for (person in f.names.subList(12, 14)) {
                if (!device.hasObject(By.text(person))) {
                    check(UiScrollable(UiSelector().resourceId("$pkg:id/contactsRecyclerView")).scrollIntoView(UiSelector().text(person)))
                }
                waitText(person)
                onView(allOf(withId(R.id.checkbox), hasSibling(withText(person)))).perform(click())
                pause(1600)
            }
            clickRoundedButton(R.id.crbDone)
            pause(3500)
            showGroup(f.newGroup)
            val added = repo.labelsFlow.value.single { it.groupName == f.newGroup }
            assertEquals(f.names.subList(12, 14).toSet(), added.contacts.map { it.name }.toSet())
            pause(4000)
            marker("promo-done")
            awaitFile("promo-stop")
        }
    }
}
