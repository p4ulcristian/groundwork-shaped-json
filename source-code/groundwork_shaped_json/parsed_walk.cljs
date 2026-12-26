(ns groundwork-shaped-json.parsed-walk
  "The way in from JSON.parse's own objects and arrays straight to shaped
   data, in one walk, inside groundwork-shaped-json. The walk of
   groundwork-shaped-json.walk goes over data, so an answer was first made
   into maps and vectors and then into maps and vectors again: on a slow
   phone a catalog's 8 MB kept the page still for seconds.

   It takes only what that walk takes, value for value, and is `refused`
   where it isn't sure; the api then makes the data and goes the long way.
   Maps, vectors, :maybe, :or, :json, refs and a :map-of whose keys are an
   :enum of keywords it goes through itself, the plain
   values (:string, :int, :double, :boolean, an id) it checks itself when
   they have no properties. Any other part is made into data and left to
   groundwork-shaped-json.walk's walk of that part."
  (:require
   [groundwork-shaped-json.json :as json]
   [groundwork-shaped-json.types :as types]
   [groundwork-shaped-json.walk :as walk]
   [malli.core :as m]))

(def ^:private refused walk/refused)

(defn- parsed-object?
  "Whether JSON.parse made x from {…}."
  [x]
  (and (some? x) (identical? "object" (js* "typeof ~{}" x)) (not (js/Array.isArray x))))

(defn- make-part-walk
  "A part this walk doesn't go through: made into data, and walked as data."
  [schema {:keys [transformer json]}]
  (let [walk (walk/make-walk schema transformer :in)]
    (fn [x]
      (walk (if (identical? "object" (js* "typeof ~{}" x)) (json/turn-parsed-into-data json x) x)))))

(declare make-walk)

(defn- inherited-key?
  "Whether every object answers something under this key though it has none
   of its own (constructor, toString)."
  [key-text]
  (js-in key-text #js {}))

(defn- make-map
  "A map of an array's keys and values, each key once: an array map up to
   eight keys, as {} grows."
  [kvs]
  (let [n (alength kvs)]
    (if (<= n 16)
      (PersistentArrayMap. nil (/ n 2) kvs nil)
      (loop [i 0 out (transient {})]
        (if (< i n)
          (recur (+ i 2) (assoc! out (aget kvs i) (aget kvs (inc i))))
          (persistent! out))))))

(defn- make-map-walk
  "A closed map's keys, each looked up by the text it travels as. A small
   map is made as the array map it is, a bigger one through a transient."
  [schema tools]
  (let [properties (m/properties schema)
        children   (m/children schema)
        key-texts  (into-array (map (comp json/find-key-text first) children))]
    (if (or (not= {:closed true} properties)
            (not-every? (comp keyword? first) children)
            (some inherited-key? key-texts))
      (make-part-walk schema tools)
      (let [n         (count children)
            ks        (into-array (map first children))
            optional? (into-array (map (fn [[_ entry-properties _]] (boolean (:optional entry-properties))) children))
            walks     (into-array (map (fn [[_ _ child]] (make-walk child tools)) children))]
        (fn [x]
          (if-not (parsed-object? x)
            refused
            (let [kvs #js []]
              (loop [i 0]
                (if (< i n)
                  (let [v (unchecked-get x (aget key-texts i))]
                    (if (undefined? v)
                      (if (aget optional? i) (recur (inc i)) refused)
                      (let [v ((aget walks i) v)]
                        (if (identical? refused v)
                          refused
                          (do (.push kvs (aget ks i) v)
                              (recur (inc i)))))))
                  (if (== (/ (alength kvs) 2) (alength (js/Object.keys x)))
                    (make-map kvs)
                    refused))))))))))

(defn- make-vector-walk [schema tools]
  (let [{:keys [min max] :as properties} (m/properties schema)]
    (if (seq (dissoc properties :min :max))
      (make-part-walk schema tools)
      (let [walk (make-walk (first (m/children schema)) tools)]
        (fn [x]
          (if-not (and (js/Array.isArray x) (or (nil? min) (<= min (alength x))) (or (nil? max) (<= (alength x) max)))
            refused
            (let [n   (alength x)
                  out (make-array n)]
              (loop [i 0]
                (if (< i n)
                  (let [v (walk (aget x i))]
                    (if (identical? refused v)
                      refused
                      (do (aset out i v) (recur (inc i)))))
                  (.fromArray PersistentVector out true))))))))))

(defn- find-enum-keywords
  "An :enum's values when they are all keywords and it has no properties."
  [schema]
  (when (and (= :enum (m/type schema)) (empty? (m/properties schema)) (every? keyword? (m/children schema)))
    (m/children schema)))

(defn- make-map-of-walk
  "A :map-of whose keys are an :enum of keywords: each key found by the text
   it travels as, each value walked."
  [schema tools]
  (let [[key-schema value-schema] (m/children schema)
        ks                        (find-enum-keywords key-schema)]
    (if (or (nil? ks) (seq (m/properties schema)))
      (make-part-walk schema tools)
      (let [keyword-by-text (js/Map.)
            walk            (make-walk value-schema tools)]
        (doseq [k ks] (.set keyword-by-text (json/find-key-text k) k))
        (fn [x]
          (if-not (parsed-object? x)
            refused
            (let [key-texts (js/Object.keys x)
                  n         (alength key-texts)
                  kvs       (make-array (* 2 n))]
              (loop [i 0]
                (if (< i n)
                  (let [key-text (aget key-texts i)
                        k        (.get keyword-by-text key-text)
                        v        (if (undefined? k) refused (walk (unchecked-get x key-text)))]
                    (if (identical? refused v)
                      refused
                      (do (aset kvs (* 2 i) k)
                          (aset kvs (inc (* 2 i)) v)
                          (recur (inc i)))))
                  (make-map kvs))))))))))

(defn- make-or-walk
  "An :or: the first child that takes the value makes it, as malli's
   decoder does."
  [schema tools]
  (if (seq (m/properties schema))
    (make-part-walk schema tools)
    (let [walks (into-array (map #(make-walk % tools) (m/children schema)))
          n     (alength walks)]
      (fn [x]
        (loop [i 0]
          (if (< i n)
            (let [v ((aget walks i) x)]
              (if (identical? refused v) (recur (inc i)) v))
            refused))))))

(defn- make-maybe-walk [schema tools]
  (let [walk (make-walk (first (m/children schema)) tools)]
    (fn [x] (if (nil? x) nil (walk x)))))

(defn- make-ref-walk
  "A ref's schema, walked; made when first used, so a recursive one ends."
  [schema tools]
  (let [walk (delay (make-walk (m/deref schema) tools))]
    (fn [x] (@walk x))))

(def ^:private plain-value-checks
  "The plain values without properties, by their type: malli's own answer
   (groundwork-shaped-json.types for a number), and nothing decodes them."
  {:string  string?
   :boolean boolean?
   :int     types/int-value?
   :double  types/double-value?})

(defn- make-id-walk
  "An id's text, in lower case, as groundwork-shaped-json.types's id-transformer
   makes it."
  []
  (fn [x] (if (types/id-text? x) (.toLowerCase x) refused)))

(defn make-walk
  "The walk of a shape (a malli schema made ready, every map closed) over
   what JSON.parse answered. tools: {:transformer :json}, the shaper's."
  [schema tools]
  (let [type   (m/type schema)
        plain? (empty? (m/properties schema))]
    (cond
      (and plain? (contains? plain-value-checks type))
      (let [fits? (get plain-value-checks type)]
        (fn [x] (if (fits? x) x refused)))

      (and plain? (= :groundwork-shaped-json/id-text type))
      (make-id-walk)

      :else
      (case type
        :map                      (make-map-walk schema tools)
        :vector                   (make-vector-walk schema tools)
        :maybe                    (make-maybe-walk schema tools)
        :map-of                   (make-map-of-walk schema tools)
        :or                       (make-or-walk schema tools)
        :json                     (make-walk (first (m/children schema)) tools)
        (:ref :schema ::m/schema) (make-ref-walk schema tools)
        (make-part-walk schema tools)))))
