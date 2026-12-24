package io.github.shekhmuhsen.opendashcam.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import javax.inject.Singleton

@Entity
data class Trip(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val endedAt: Long = 0,
    val meters: Double = 0.0,
    val topKmh: Double = 0.0,
    val movingMs: Long = 0,
)

@Entity(indices = [Index("tripId")])
data class Clip(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: Long,
    val path: String,
    val startedAt: Long,
    val realMs: Long,
    val videoMs: Long,
    val speed: Float,
    val bytes: Long,
    val locked: Boolean = false,
    val highlight: Boolean = false,
    val shrunk: Boolean = false,
)

/** kind: highlight, impact, brake, pause, resume. */
@Entity(indices = [Index("tripId")])
data class Event(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: Long, val at: Long, val kind: String, val lat: Double?, val lon: Double?,
)

@Entity(indices = [Index("tripId")])
data class TrackPoint(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: Long, val at: Long, val lat: Double, val lon: Double, val kmh: Float,
)

@Dao
interface TripDao {
    @Insert suspend fun add(trip: Trip): Long
    @Update suspend fun update(trip: Trip)
    @Insert suspend fun add(clip: Clip): Long
    @Update suspend fun update(clip: Clip)
    @Insert suspend fun add(event: Event)
    @Insert suspend fun add(point: TrackPoint)

    @Query("SELECT * FROM Trip ORDER BY startedAt DESC") fun trips(): Flow<List<Trip>>
    @Query("SELECT * FROM Trip WHERE id = :id") suspend fun trip(id: Long): Trip?
    @Query("SELECT * FROM Clip ORDER BY startedAt") fun allClips(): Flow<List<Clip>>
    @Query("SELECT * FROM Clip WHERE tripId = :trip ORDER BY startedAt") suspend fun clips(trip: Long): List<Clip>
    @Query("SELECT * FROM Clip WHERE locked = 0 AND highlight = 0 ORDER BY startedAt LIMIT 1") suspend fun oldestDeletable(): Clip?
    @Query("SELECT * FROM Clip WHERE shrunk = 0 AND startedAt < :before ORDER BY startedAt LIMIT 20") suspend fun toShrink(before: Long): List<Clip>
    @Query("SELECT COALESCE(SUM(bytes), 0) FROM Clip") suspend fun totalBytes(): Long
    @Query("SELECT path FROM Clip") suspend fun paths(): List<String>
    @Query("UPDATE Clip SET locked = :locked WHERE id = :id") suspend fun lock(id: Long, locked: Boolean)
    @Query("UPDATE Clip SET bytes = :bytes WHERE id = :id") suspend fun resize(id: Long, bytes: Long)
    @Query("DELETE FROM Clip WHERE id = :id") suspend fun deleteClip(id: Long)
    @Query("DELETE FROM Trip WHERE id = :id") suspend fun deleteTrip(id: Long)
    @Query("DELETE FROM Event WHERE tripId = :id") suspend fun deleteEvents(id: Long)
    @Query("DELETE FROM TrackPoint WHERE tripId = :id") suspend fun deletePoints(id: Long)
    @Query("SELECT * FROM Event WHERE tripId = :trip ORDER BY at") suspend fun events(trip: Long): List<Event>
    @Query("SELECT * FROM TrackPoint WHERE tripId = :trip ORDER BY at") suspend fun track(trip: Long): List<TrackPoint>
}

@Database(entities = [Trip::class, Clip::class, Event::class, TrackPoint::class], version = 1, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun dao(): TripDao
}

@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides @Singleton
    fun db(@ApplicationContext context: Context): AppDb = Room.databaseBuilder(context, AppDb::class.java, "trips").build()

    @Provides fun dao(db: AppDb): TripDao = db.dao()
}
