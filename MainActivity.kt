package com.example.fsiapp

import android.os.Bundle
import com.google.android.material.snackbar.Snackbar
import androidx.appcompat.app.AppCompatActivity
import androidx.navigation.findNavController
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.navigateUp
import androidx.navigation.ui.setupActionBarWithNavController
import android.view.Menu
import android.view.MenuItem
import com.example.fsiapp.databinding.ActivityMainBinding
// these two are for doing Matlab's audioread for fs
import android.media.MediaExtractor
import android.media.MediaFormat
// these three are to decodeWavToArray
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.content.Context
import android.content.res.AssetFileDescriptor
import com.example.fsiapp.R
import android.util.Log

class MainActivity : AppCompatActivity() {

    private lateinit var appBarConfiguration: AppBarConfiguration
    private lateinit var binding: ActivityMainBinding

    val transmitted_frequency = 5000

    val speed_of_sound = 345
    val window_duration = 0.1
    val numtaps = 300
    val fir_order = 16383

    // we use 'lateinit' because we will assign them inside OnCreate
    lateinit var y: DoubleArray
    // this is a default value we're using for fs, which is typically used in wav audio files
    // we update this with a more accurate value in func getFS
    var fs: Int = 44100

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // essentially, our audio_file_path
        val audioResourceId = R.raw.tx5k7k // get the id from file path, which is what you need to do in kotlin


        fs = getFS(this,audioResourceId)
        y = audioread(audioResourceId)
        var t_1 = vectorization_t1() // the time vector from matlab code
        val signal_strength = arrAbs(y)
        val chart = findViewById<com.github.mikephil.charting.charts.LineChart>(R.id.lineChart)

        val entries = ArrayList<com.github.mikephil.charting.data.Entry>()
        // We only plot a portion if the file is huge, but for now:
        /*for (i in t_1.indices) {
            entries.add(com.github.mikephil.charting.data.Entry(t_1[i].toFloat(), y[i].toFloat()))
        }*/
        // Instead of plotting every point, let's plot every 1000th sample
        // This reduces 11 million points to 11,000 points (much faster!)
        val skip = 100000
        for (i in 0 until y.size step skip) {
            entries.add(com.github.mikephil.charting.data.Entry(t_1[i].toFloat(), y[i].toFloat()))
        }

        val lineDataSet = com.github.mikephil.charting.data.LineDataSet(entries, "Signal Strength")
        lineDataSet.color = android.graphics.Color.BLUE
        lineDataSet.setDrawCircles(false)

        chart.data = com.github.mikephil.charting.data.LineData(lineDataSet)
        chart.invalidate() // Refresh plot

        // below, we are starting from after the spectogram line in the matlab code

        // x = x(1*fs+1:end) && x = x(1*fs:20*fs)
        val xStart = 1 * fs // + 1 handled sine kotlin is 0-indexed
        val xEnd = 20 * fs // total number of samples we want, which is 20 seconds worth

        val endSample = xStart + xEnd
        var finalSize = endSample
        if (endSample > y.size) {
            finalSize = y.size
        }

        var x = y.sliceArray(xStart until finalSize)
        var xMax = x.maxOrNull() // gets max value
        var xMin = x.minOrNull() // gets min value
        // default values to avoid null errors
        if (xMax == null){
            xMax = 1.0
        }
        if (xMin == null){
            xMin = -1.0
        }

        val range = xMax - xMin
        var divideBy = range
        if (range == 0.0){
            divideBy = 1.0
        }

        // for each i in x
        for (i in x.indices){
            x[i] = x[i] / (xMax - xMin)
        }


    }

    // function written by GPT, as a native version of the matlab code doesn't exist
    fun decodeWavFromRaw(context: android.content.Context, resId: Int): ShortArray {
        val inputStream = context.resources.openRawResource(resId)
        // wav audio starts at n = 44 bytes, therefore we use this
        inputStream.skip(44)

        // this is to save memory, since we're not going to plot every thing
        val bytes = inputStream.readBytes()
        // divide by two to save memory further
        val shorts = ShortArray(bytes.size/2)
        java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
        inputStream.close()
        return shorts
    }

    fun audioread(resId: Int) : DoubleArray {
        // [x, fs] = audioread(audio_file_path);
        //x = x(:, 1);% 只保留左声道
        // Convert sound to array
        val x = decodeWavFromRaw(this, resId)

        // as mentioned in my analysation from last time of the MatLab code
        // that we need just the left channel (x = x(:, 1))

        // In MatLab, x is a matrix where the columns are channels
        // In Kotlin, x would be a single array
        // this creates an empty array
        val leftChannel = DoubleArray(size = x.size / 2)

        for (i in leftChannel.indices) {
            // so, the array is in format of [left, right, left, right, ..., ...]
            // therefore, leftChannel is now [L, L, L, ...]
            // according to Gemini, dividing by 32768 will allow us to match
            // audio scale used by MatLab
            leftChannel[i] = x[i * 2].toDouble() / 32768
        }

        return leftChannel
    }
    fun getFS(context: Context, resId: Int): Int{
        val extractor = MediaExtractor(); // extract coded data from a data source
        var fs = 44100 // default value as a standard in case we can't get fs

        try {
            val afd: AssetFileDescriptor = context.resources.openRawResourceFd(resId)

            // Instead of a string path, we use the FileDescriptor + Start Offset + Length
            extractor.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            afd.close() // Close the descriptor after setting the source
            val format = extractor.getTrackFormat(0)

            // makes sure that the key for the audio data exists
            // if it doesn't, just use the predefined fs
            if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                // this line actually gets the fs
                fs = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            }
        } catch (e: Exception){
            // just print error
            e.printStackTrace()
        } finally {
            // free resources, like freeing memory in C++
            extractor.release()
        }

        return fs
    }

    fun vectorization_t1() : DoubleArray {
        // array to hold the time values
        val t_1 = DoubleArray(y.size)

        // this loop does the vectorization of line:
        // t_1 = (0:length(y)-1) / fs;
        // so, until length(y)-1
        for (i in 0 until y.size) {
            // store everything and divide by fs
            t_1[i] = i.toDouble() / fs
        }
        return t_1
    }

    // this is to do the abs(y) in the MatLab code
    fun arrAbs(arr: DoubleArray) : DoubleArray{
        for (i in 0 until arr.size){
            if (arr[i] < 0){
                arr[i] *= -1
            }
        }
        return arr
    }
}