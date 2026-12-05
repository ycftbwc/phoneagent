package dev.phoneagent.app.shizuku

import android.os.Parcel
import android.os.Parcelable

data class ExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val durationMs: Long,
    val truncated: Boolean = false,
) : Parcelable {
    constructor(parcel: Parcel) : this(
        exitCode = parcel.readInt(),
        stdout = parcel.readString() ?: "",
        stderr = parcel.readString() ?: "",
        durationMs = parcel.readLong(),
        truncated = parcel.readByte() != 0.toByte(),
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeInt(exitCode)
        parcel.writeString(stdout)
        parcel.writeString(stderr)
        parcel.writeLong(durationMs)
        parcel.writeByte(if (truncated) 1 else 0)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<ExecResult> {
        override fun createFromParcel(parcel: Parcel): ExecResult = ExecResult(parcel)
        override fun newArray(size: Int): Array<ExecResult?> = arrayOfNulls(size)
    }
}
