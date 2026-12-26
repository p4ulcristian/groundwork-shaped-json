(ns groundwork-shaped-json.parsed-walk-test
  "An answer read straight from what JSON.parse made is the answer read the
   long way (JSON data first, then shaped data): the same value, or the same
   errors, for data that fits and for data spoiled in every way we know."
  (:require
   [clojure.test :refer [deftest is]]
   [clojure.walk]
   [groundwork-shaped-json.api :as shaped-json]
   [groundwork-shaped-json.big :as big]
   [groundwork-shaped-json.test-shapers :refer [test-shaper]]
   [malli.core :as m]
   [malli.generator :as mg]))

(defn- the-long-way [shape text]
  (shaped-json/turn-json-data-into-shaped-data-or-errors test-shaper shape (shaped-json/turn-json-text-into-data test-shaper text)))

(defn- straight [shape text]
  (shaped-json/turn-parsed-json-into-shaped-data-or-errors test-shaper shape (shaped-json/parse-json-text text)))

(defn- comparable
  "An answer with each exact decimal as its text: two big.js objects of one
   number are never =."
  [answer]
  (let [{:keys [decimal? text]} big/big]
    (clojure.walk/postwalk #(if (decimal? %) [:decimal (text %)] %) answer)))

(defn- same-both-ways? [shape text]
  (= (comparable (the-long-way shape text)) (comparable (straight shape text))))

(def ^:private look-numbers
  [:map-of [:enum :color :roughness :look/tint] [:or [:or :string :double :boolean] [:vector :double] [:map-of [:enum :layers :mode] [:or :string [:vector :int]]]]])

(def ^:private shapes
  {"plain values"      [:map [:a/text :string] [:a/whole :int] [:a/number :double] [:a/yes :boolean] [:a/id :uuid]]
   "limits"            [:map [:a/text [:string {:min 1 :max 3}]] [:a/whole [:int {:min 0 :max 10}]] [:a/list [:vector {:min 1 :max 2} :int]]]
   "optional, maybe"   [:map [:a/one {:optional true} :string] [:a/two {:optional true} [:maybe :int]] [:three [:maybe [:map [:x :int]]]]]
   "more than eight"   (into [:map] (map (fn [i] [(keyword "k" (str "n" i)) {:optional (even? i)} :int])) (range 12))
   "a big map-of"      [:map-of :string :int]
   "keyword map-of"    look-numbers
   "whole number keys" [:map-of :int :string]
   "or"                [:or :int [:vector :int] [:map [:a :string]] [:map [:a :int]]]
   "or, an id first"   [:or :uuid :string]
   "enums"             [:map [:a/kind [:enum :one :two]] [:a/text-kind [:enum "one" "two"]] [:a/set [:set :int]]]
   "any"               [:map [:a :any] [:b [:json :any]] [:c [:json [:vector [:map [:d :int]]]]]]
   "tuple"             [:vector [:tuple :string :int]]
   "tagged"            [:multi {:dispatch :a/kind} [:one [:map [:a/kind [:= :one]] [:a/n :int]]] [:two [:map [:a/kind [:= :two]] [:a/s :string]]]]
   "recursive"         [:schema {:registry {::node [:map [:name :string] [:parts [:vector [:ref ::node]]]]}} ::node]
   "inherited names"   [:map [:constructor {:optional true} :string] [:toString {:optional true} :int] [:a :int]]
   "a decimal, days"   [:map [:a/total :decimal] [:a/day :time/local-date] [:a/at {:optional true} :time/instant]]})

(def ^:private texts
  "What a server, or a bug, may send where one of the shapes is."
  ["null" "1" "1.5" "9007199254740993" "\"9007199254740993\"" "\"x\"" "\"\"" "true" "[]" "{}" "[1,2]" "[1.5]" "[null]"
   "{\"a\":\"x\"}" "{\"a\":1}" "{\"a\":1,\"constructor\":\"x\"}" "{\"a\":1,\"toString\":2}" "{\"a\":1,\"__proto__\":{\"b\":1}}"
   "{\"color\":\"#fff\",\"roughness\":0.5,\"look/tint\":[1,2]}" "{\"color\":null}" "{\"colour\":1}" "{\"color\":{\"layers\":[1],\"mode\":\"x\"}}"
   "{\"1\":\"a\",\"042\":\"b\"}" "{\"a/total\":\"12.30\",\"a/day\":\"2026-11-15\"}" "{\"a/total\":12.3,\"a/day\":\"2026-02-30\"}"
   "{\"a/kind\":\"one\",\"a/n\":1}" "{\"a/kind\":\"one\",\"a/n\":1,\"a/s\":\"x\"}" "{\"a/kind\":\"three\"}"
   "{\"name\":\"a\",\"parts\":[{\"name\":\"b\",\"parts\":[],\"secret\":1}]}" "[[\"a\",1],[\"b\"]]"
   "\"7F3C1E2A-0000-4000-8000-000000000001\"" "\"7f3c1e2a-0000-4000-8000-00000000000g\""])

(deftest every-shape-reads-every-text-as-the-long-way-does
  (doseq [[shape-name shape] shapes, text texts]
    (is (same-both-ways? shape text) (str shape-name " " text))))

(defn- spoil
  "JSON text with one thing changed somewhere in it, chosen by n."
  [text n]
  (let [parsed (js/JSON.parse text)
        places #js []
        walk   (fn walk [x] (when (and (some? x) (= "object" (goog/typeOf x)))
                              (doseq [k (js/Object.keys x)] (.push places #js [x k]) (walk (unchecked-get x k))))
                              (when (js/Array.isArray x) (dotimes [i (.-length x)] (.push places #js [x i]) (walk (aget x i)))))]
    (walk parsed)
    (if (zero? (.-length places))
      text
      (let [place  (aget places (mod n (.-length places)))
            holder (aget place 0)
            k      (aget place 1)
            new    [nil 1 -1.5 "x" true #js [] #js {} #js {"a" 1} "9007199254740993"]]
        (case (mod (quot n 7) 3)
          0 (unchecked-set holder k (nth new (mod n (count new))))
          1 (if (js/Array.isArray holder) (.push holder 1) (js-delete holder k))
          2 (if (js/Array.isArray holder) (.push holder nil) (unchecked-set holder "secret/key" 1)))
        (js/JSON.stringify parsed)))))

(deftest made-up-data-and-the-same-spoiled
  ;; malli makes no data for :json, whose shapes have the texts above
  (doseq [[shape-name shape] (dissoc shapes "inherited names" "any")]
    (let [schema (m/schema shape {:registry (:registry test-shaper)})]
      (doseq [seed (range 60)]
        (let [data (mg/generate schema {:seed seed :size 12 :registry (:registry test-shaper)})
              json (:json-data (shaped-json/turn-shaped-data-into-json-data-or-errors test-shaper shape data))
              text (shaped-json/turn-data-into-json-text test-shaper json)]
          (is (same-both-ways? shape text) (str shape-name " " text))
          (doseq [n (map #(+ (* 31 seed) (* 5 %)) (range 6))
                  :let [spoiled (spoil text n)]]
            (is (same-both-ways? shape spoiled) (str shape-name " spoiled " spoiled))))))))

(deftest small-maps-are-array-maps-bigger-ones-hash-maps
  ;; as {} grows by assoc, so nothing downstream sees another kind of map
  (let [ks (fn [n] (map #(keyword (str "k" %)) (range n)))
        of (fn [n] (:shaped-data (straight (into [:map] (map #(vector % :int)) (ks n))
                                           (js/JSON.stringify (clj->js (zipmap (ks n) (range)))))))]
    (is (instance? PersistentArrayMap (of 8)))
    (is (instance? PersistentHashMap (of 9)))
    (is (= (zipmap (ks 9) (range)) (of 9)))
    (is (= (hash (zipmap (ks 9) (range))) (hash (of 9))))))

(deftest what-is-not-json-throws
  (is (thrown? :default (shaped-json/parse-json-text "<html>"))))
