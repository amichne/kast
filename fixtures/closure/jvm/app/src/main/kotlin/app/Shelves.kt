package app

import shelves.Labels
import shelves.Shelf

fun shelfRead(shelf: Shelf): Int = shelf.size //#shelf-size-kotlin

fun labelRead(labels: Labels): Char = labels[0] //#labels-char-at-kotlin
